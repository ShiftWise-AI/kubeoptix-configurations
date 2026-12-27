package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@ApplicationScoped
public class GeminiModelValidationService {
    static final int MAX_CONCURRENT_REQUESTS = 4;
    static final Semaphore REQUEST_SLOTS = new Semaphore(MAX_CONCURRENT_REQUESTS);
    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.gemini.models-url",
            defaultValue = "https://generativelanguage.googleapis.com/v1beta/models")
    String modelsUrl;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.gemini.validation-read-timeout-ms", defaultValue = "45000")
    long validationReadTimeoutMs = 45_000;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    Duration requestTimeout;

    public boolean validate(String model, String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "A Gemini credential is required.");
        }
        String modelId = model != null && model.startsWith("models/") ? model.substring(7) : model;
        if (modelId == null || modelId.length() > 160 || !modelId.matches("[A-Za-z0-9._-]+")) {
            throw new LlmModelDiscoveryException(400, "A valid Gemini model ID is required.");
        }

        GeminiGenerateContentRequest requestBody = GeminiGenerateContentRequest.forModel(modelId);

        try {
            String base = modelsUrl(modelsUrl);
            Duration validationTimeout = validationReadTimeout();
            long start = System.nanoTime();
            if (!REQUEST_SLOTS.tryAcquire(validationTimeout.toNanos(), TimeUnit.NANOSECONDS)) {
                throw new LlmModelDiscoveryException(504, "Gemini validation timed out waiting for capacity.");
            }
            HttpResponse<String> response;
            try {
                response = sendGenerateContent(base, modelId, credential, requestBody, start, validationTimeout);
                if (response.statusCode() == 400
                        && requestBody.generationConfig().thinkingConfig() != null
                        && unsupportedThinkingParameter(response.body())) {
                    response = sendGenerateContent(base, modelId, credential,
                            GeminiGenerateContentRequest.withoutThinking(), start, validationTimeout);
                }
            } finally {
                REQUEST_SLOTS.release();
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw providerFailure(response.statusCode(), "validation", response.body(), objectMapper, credential);
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null || !root.isObject() || !root.path("candidates").isArray()) {
                throw new LlmModelDiscoveryException(502, "Gemini returned an invalid response.");
            }
            return true;
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid Gemini credential or service configuration.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "Gemini validation was interrupted.", exception);
        } catch (HttpTimeoutException exception) {
            throw new LlmModelDiscoveryException(504, "Gemini validation timed out.", exception);
        } catch (JsonProcessingException exception) {
            throw new LlmModelDiscoveryException(502, "Gemini returned an invalid response.");
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(503, "Gemini validation service is unavailable.");
        }
    }

    private HttpResponse<String> sendGenerateContent(String base, String modelId, String credential,
            GeminiGenerateContentRequest requestBody, long start, Duration validationTimeout)
            throws IOException, InterruptedException {
        long remaining = validationTimeout.toNanos() - (System.nanoTime() - start);
        if (remaining <= 0) {
            throw new HttpTimeoutException("Gemini validation timed out.");
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(base + "/" + modelId + ":generateContent"))
                .timeout(Duration.ofNanos(remaining))
                .header("x-goog-api-key", credential)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(requestBody)))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    Duration validationReadTimeout() {
        return requestTimeout != null ? requestTimeout : Duration.ofMillis(validationReadTimeoutMs);
    }

    private static boolean unsupportedThinkingParameter(String body) {
        if (body == null) {
            return false;
        }
        String normalized = body.toLowerCase(Locale.ROOT);
        return normalized.contains("thinking")
                || normalized.contains("thinkingconfig")
                || normalized.contains("thinkinglevel")
                || normalized.contains("thinkingbudget");
    }

    static String modelsUrl(String configured) {
        URI uri = URI.create(configured);
        if (!uri.isAbsolute() || uri.getHost() == null || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !List.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Invalid Gemini URL");
        }
        String path = uri.getRawPath().replaceAll("/+$", "");
        boolean hadModels = false;
        boolean hadVersion = false;
        while (path.endsWith("/models") || path.endsWith("/v1beta")) {
            if (path.endsWith("/models")) {
                hadModels = true;
                path = path.substring(0, path.length() - "/models".length());
            } else {
                hadVersion = true;
                path = path.substring(0, path.length() - "/v1beta".length());
            }
        }
        if (hadVersion || !hadModels && path.isEmpty()) {
            path += "/v1beta";
        }
        return uri.getScheme() + "://" + uri.getRawAuthority() + path + "/models";
    }

    static LlmModelDiscoveryException providerFailure(int status, String operation, String body, ObjectMapper mapper,
            String credential) {
        int responseStatus = status == 429 ? 429 : status >= 500 ? 503 : 502;
        String category = switch (status) {
            case 401, 403 -> "credential or permission rejected";
            case 400 -> invalidApiKey(body, mapper) ? "credential rejected" : "invalid payload or credential";
            case 404 -> "model or URL not found";
            case 429 -> "quota or rate limit reached";
            default -> status >= 500 ? "service unavailable" : "request rejected";
        };
        String detail = providerMessage(body, mapper, credential);
        return new LlmModelDiscoveryException(responseStatus, status,
                "Gemini " + operation + " failed: " + category + " (HTTP " + status + ")."
                        + (detail.isBlank() ? "" : " " + detail));
    }

    private static String providerMessage(String body, ObjectMapper mapper, String credential) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonNode root = mapper.readTree(body);
            if (root == null) {
                return "";
            }
            JsonNode message = root.path("error").path("message");
            if (!message.isTextual()) {
                return "";
            }
            String sanitized = message.asText().replace(credential, "[REDACTED]")
                    .replaceAll("(?i)" + Pattern.quote(URLEncoder.encode(credential, StandardCharsets.UTF_8)),
                            "[REDACTED]")
                    .replaceAll("(?i)\\bbearer\\s+[^\\s&,;]+", "Bearer [REDACTED]")
                    .replaceAll("(?i)(api[_ -]?key|x-goog-api-key|authorization|bearer|key)(\\s*[:=]\\s*|\\s+)[^\\s&,;]+",
                            "$1$2[REDACTED]")
                    .replaceAll("[\\p{Cntrl}]+", " ");
            return sanitized.length() > 500 ? sanitized.substring(0, 500) : sanitized;
        } catch (JsonProcessingException exception) {
            return "";
        }
    }

    private static boolean invalidApiKey(String body, ObjectMapper mapper) {
        try {
            JsonNode root = mapper.readTree(body);
            if (root != null) {
                for (JsonNode detail : root.path("error").path("details")) {
                    if ("API_KEY_INVALID".equals(detail.path("reason").asText())
                            || "API_KEY_EXPIRED".equals(detail.path("reason").asText())) {
                        return true;
                    }
                }
            }
        } catch (JsonProcessingException exception) {
            return false;
        }
        return false;
    }
}
