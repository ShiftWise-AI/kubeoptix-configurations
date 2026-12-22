package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

@ApplicationScoped
public class CursorSdkService {

    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.cursor.sdk-executable", defaultValue = "python3")
    String sdkExecutable;

    @Inject
    @ConfigProperty(name = "kubeoptix.cursor.sdk-helper",
            defaultValue = "src/main/python/cursor_sdk_helper.py")
    String sdkHelper;

    @Inject
    @ConfigProperty(name = "kubeoptix.cursor.timeout-seconds", defaultValue = "30")
    int timeoutSeconds;

    public List<String> discoverModels(String credential) {
        CursorSdkResult result = execute("models", null, credential);
        if (result.errorCode() != null) {
            throw cursorError(result.errorCode());
        }
        try {
            JsonNode root = objectMapper.readTree(result.output());
            JsonNode models = root == null ? null : root.get("models");
            if (models == null || !models.isArray()) {
                throw new LlmModelDiscoveryException(502, "Cursor SDK returned a malformed model response.");
            }
            Set<String> ids = new LinkedHashSet<>();
            for (JsonNode model : models) {
                String id = model.isTextual() ? model.asText() : model.path("id").asText();
                if (id != null && !id.isBlank()) {
                    ids.add(id.trim());
                }
            }
            return new ArrayList<>(ids);
        } catch (LlmModelDiscoveryException exception) {
            throw exception;
        } catch (IOException | RuntimeException exception) {
            throw new LlmModelDiscoveryException(502, "Cursor SDK returned a malformed model response.", exception);
        }
    }

    public CursorModelValidationResponse validateModel(String model, String credential) {
        if (model == null || model.isBlank() || model.length() > 160 || !model.matches("[A-Za-z0-9._:/-]+")) {
            throw new LlmModelDiscoveryException(400, "A valid Cursor model ID is required.");
        }
        CursorSdkResult result = execute("validate", model.trim(), credential);
        if ("timeout".equals(result.errorCode())) {
            return new CursorModelValidationResponse(false, true);
        }
        if ("inconclusive".equals(result.errorCode())) {
            return new CursorModelValidationResponse(false, true);
        }
        if (result.errorCode() != null) {
            throw cursorError(result.errorCode());
        }
        try {
            JsonNode root = objectMapper.readTree(result.output());
            if (root == null || !root.isObject()) {
                return new CursorModelValidationResponse(false, true);
            }
            boolean valid = root.path("valid").asBoolean(false);
            boolean inconclusive = !valid || root.path("inconclusive").asBoolean(false);
            return new CursorModelValidationResponse(valid, inconclusive);
        } catch (IOException | RuntimeException exception) {
            throw new LlmModelDiscoveryException(502, "Cursor SDK returned a malformed validation response.", exception);
        }
    }

    CursorSdkResult execute(String operation, String model, String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "A Cursor credential is required.");
        }
        try {
            ProcessBuilder builder = new ProcessBuilder(
                    sdkExecutable,
                    "-u",
                    sdkHelper,
                    operation);
            if (model != null) {
                builder.command().add(model);
            }
            builder.environment().put("CURSOR_API_KEY", credential);
            builder.environment().remove("CURSOR_API_KEY".toLowerCase());
            builder.redirectErrorStream(false);
            Process process = builder.start();

            Thread stdoutReader = readAsync(process.getInputStream());
            Thread stderrReader = readAsync(process.getErrorStream());
            stdoutReader.start();
            stderrReader.start();
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroy();
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
                stdoutReader.join(Duration.ofSeconds(1).toMillis());
                stderrReader.join(Duration.ofSeconds(1).toMillis());
                return new CursorSdkResult(null, "timeout");
            }
            stdoutReader.join();
            stderrReader.join();

            String output = stdoutReader instanceof CapturingThread capture ? capture.output() : "";
            String error = stderrReader instanceof CapturingThread capture ? capture.output() : "";
            if (process.exitValue() != 0) {
                String code = parseErrorCode(error);
                return new CursorSdkResult(output, code);
            }
            return new CursorSdkResult(output, null);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(502,
                    "Cursor SDK is unavailable. Verify the SDK installation and runtime dependencies.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return new CursorSdkResult(null, "timeout");
        }
    }

    private CapturingThread readAsync(java.io.InputStream input) {
        return new CapturingThread(input);
    }

    private String parseErrorCode(String error) {
        if (error == null || error.isBlank()) {
            return "provider";
        }
        try {
            JsonNode root = objectMapper.readTree(error);
            JsonNode code = root == null ? null : root.path("error").path("code");
            return code.isMissingNode() ? "provider" : code.asText("provider");
        } catch (IOException | RuntimeException exception) {
            String lowered = error.toLowerCase(java.util.Locale.ROOT);
            if (lowered.contains("auth") || lowered.contains("401") || lowered.contains("unauthorized")) {
                return "auth";
            }
            if (lowered.contains("403") || lowered.contains("permission")) {
                return "permission";
            }
            if (lowered.contains("429") || lowered.contains("rate")) {
                return "rate_limit";
            }
            if (lowered.contains("404") || lowered.contains("unsupported")) {
                return "unsupported_model";
            }
            if (lowered.contains("timeout") || lowered.contains("timed out")) {
                return "timeout";
            }
            return "provider";
        }
    }

    private LlmModelDiscoveryException cursorError(String code) {
        return switch (code) {
            case "auth" -> new LlmModelDiscoveryException(502,
                    "Cursor authentication failed. Check or replace the Cursor credential.");
            case "permission" -> new LlmModelDiscoveryException(403,
                    "Cursor rejected the request because the credential lacks permission.");
            case "unsupported_model" -> new LlmModelDiscoveryException(400,
                    "The selected Cursor model is unsupported or unavailable.");
            case "rate_limit" -> new LlmModelDiscoveryException(429,
                    "Cursor quota or rate limit reached.");
            case "timeout" -> new LlmModelDiscoveryException(502,
                    "The Cursor SDK request timed out.");
            case "malformed" -> new LlmModelDiscoveryException(502,
                    "Cursor SDK returned a malformed response.");
            default -> new LlmModelDiscoveryException(502,
                    "Cursor SDK request failed. Check SDK availability and provider status.");
        };
    }

    record CursorSdkResult(String output, String errorCode) {
    }

    private static final class CapturingThread extends Thread {
        private final java.io.InputStream input;
        private volatile String output = "";

        private CapturingThread(java.io.InputStream input) {
            this.input = input;
        }

        @Override
        public void run() {
            try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                input.transferTo(bytes);
                output = bytes.toString(StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                output = "";
            }
        }

        private String output() {
            return output;
        }
    }
}
