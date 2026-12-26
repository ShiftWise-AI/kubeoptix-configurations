package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@ApplicationScoped
public class XAiModelValidationService {
    static final int MAX_CONCURRENT_REQUESTS = 4;
    static final Semaphore REQUEST_SLOTS = new Semaphore(MAX_CONCURRENT_REQUESTS);

    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.xai.models-url", defaultValue = "https://api.x.ai/v1/models")
    String modelsUrl;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.xai.responses-url", defaultValue = "https://api.x.ai/v1/responses")
    String responsesUrl;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    Duration discoveryTimeout = Duration.ofSeconds(20);
    Duration validationTimeout = Duration.ofSeconds(30);
    Duration verificationBudget = Duration.ofSeconds(30);

    private record Verification(int index, boolean valid) {}

    private static class CredentialRejectedException extends LlmModelDiscoveryException {
        CredentialRejectedException(String message) {
            super(502, 400, message);
        }
    }

    public LlmModelDiscoveryService.DiscoveryResult discover(String credential) {
        requireCredential(credential);
        JsonNode root = send(modelsUrl, credential, null, discoveryTimeout, "model discovery");
        if (!root.isObject() || !root.path("data").isArray()) {
            throw invalidResponse("model discovery");
        }
        Set<String> models = new LinkedHashSet<>();
        for (JsonNode item : root.path("data")) {
            if (!item.isObject() || !item.path("id").isTextual()
                    || !validModel(item.path("id").asText())) {
                throw invalidResponse("model discovery");
            }
            JsonNode context = item.path("context_length");
            if (!context.isMissingNode() && !context.isNull()
                    && (!context.isIntegralNumber() || !context.canConvertToLong() || context.asLong() < 0)) {
                throw invalidResponse("model discovery");
            }
            String model = item.path("id").asText();
            if (model.equals(credential)) {
                throw invalidResponse("model discovery");
            }
            String lower = model.toLowerCase(Locale.ROOT);
            if (List.of("embedding", "aqa", "imagen", "imagine", "image", "video", "veo", "tts",
                    "audio", "voice", "whisper", "robotics").stream().anyMatch(lower::contains)
                    || !context.isMissingNode() && !context.isNull() && context.asLong() < 32768
                    || item.hasNonNull("image_price") && !item.hasNonNull("completion_text_token_price")) {
                continue;
            }
            models.add(model);
        }
        return verifyModels(new ArrayList<>(models), credential);
    }

    public boolean validate(String model, String credential) {
        return validate(model, credential, validationTimeout);
    }

    private boolean validate(String model, String credential, Duration timeout) {
        requireCredential(credential);
        if (!validModel(model)) {
            throw new LlmModelDiscoveryException(400, "A valid xAI model ID is required.");
        }

        Map<String, Object> tool = Map.of(
                "type", "function",
                "name", "availability_probe",
                "description", "Confirm that function calling works.",
                "parameters", Map.of(
                        "type", "object",
                        "properties", Map.of("status", Map.of("type", "string")),
                        "required", List.of("status")));
        Map<String, Object> body = Map.of(
                "model", model,
                "input", List.of(Map.of("role", "user", "content", "Call availability_probe with status ok.")),
                "tools", List.of(tool),
                "tool_choice", Map.of("type", "function", "name", "availability_probe"),
                "max_output_tokens", 1024,
                "store", false);

        JsonNode root = send(responsesUrl, credential, body, timeout, "validation");
        if (!root.isObject() || !root.path("status").isTextual() || !root.path("output").isArray()) {
            throw invalidResponse("validation");
        }
        for (JsonNode item : root.path("output")) {
            if (!item.isObject() || !item.path("type").isTextual()) {
                throw invalidResponse("validation");
            }
            if ("completed".equals(root.path("status").asText())
                    && "function_call".equals(item.path("type").asText())
                    && "availability_probe".equals(item.path("name").asText())) {
                return true;
            }
        }
        return false;
    }

    private LlmModelDiscoveryService.DiscoveryResult verifyModels(List<String> models, String credential) {
        if (models.isEmpty()) {
            return new LlmModelDiscoveryService.DiscoveryResult(List.of(), 0);
        }
        long start = System.nanoTime();
        boolean[] verified = new boolean[models.size()];
        int completed = 0;
        int next = 0;
        List<Future<Verification>> futures = new ArrayList<>();
        var executor = Executors.newFixedThreadPool(MAX_CONCURRENT_REQUESTS);
        CompletionService<Verification> results = new ExecutorCompletionService<>(executor);
        try {
            while (completed < models.size()) {
                while (next < models.size() && next - completed < MAX_CONCURRENT_REQUESTS) {
                    int index = next++;
                    futures.add(results.submit(() -> {
                        long remaining = verificationBudget.toNanos() - (System.nanoTime() - start);
                        if (remaining <= 0) {
                            return new Verification(index, false);
                        }
                        try {
                            return new Verification(index, validate(models.get(index), credential,
                                    Duration.ofNanos(Math.min(remaining, validationTimeout.toNanos()))));
                        } catch (LlmModelDiscoveryException exception) {
                            if ((exception.providerStatusCode() == 400
                                    && !(exception instanceof CredentialRejectedException))
                                    || exception.providerStatusCode() == 404 || exception.statusCode() == 504) {
                                return new Verification(index, false);
                            }
                            throw exception;
                        }
                    }));
                }
                long remaining = verificationBudget.toNanos() - (System.nanoTime() - start);
                if (remaining <= 0) {
                    break;
                }
                Future<Verification> future = results.poll(remaining, TimeUnit.NANOSECONDS);
                if (future == null) {
                    break;
                }
                Verification result = future.get();
                verified[result.index()] = result.valid();
                completed++;
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "xAI model discovery was interrupted.");
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof LlmModelDiscoveryException failure) {
                throw failure;
            }
            throw new LlmModelDiscoveryException(502, "xAI model verification failed.");
        } finally {
            futures.forEach(future -> future.cancel(true));
            executor.shutdownNow();
        }
        List<String> confirmed = new ArrayList<>();
        for (int i = 0; i < models.size(); i++) {
            if (verified[i]) {
                confirmed.add(models.get(i));
            }
        }
        return new LlmModelDiscoveryService.DiscoveryResult(confirmed, models.size() - confirmed.size());
    }

    private JsonNode send(String url, String credential, Map<String, Object> body, Duration timeout, String operation) {
        long start = System.nanoTime();
        try {
            URI uri = URI.create(url);
            if (!uri.isAbsolute() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawFragment() != null || uri.getRawQuery() != null
                    || !List.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Invalid service URL");
            }
            if (!REQUEST_SLOTS.tryAcquire(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
                throw new LlmModelDiscoveryException(504, "xAI " + operation + " timed out waiting for capacity.");
            }
            HttpResponse<String> response;
            try {
                long remaining = timeout.toNanos() - (System.nanoTime() - start);
                if (remaining <= 0) {
                    throw new LlmModelDiscoveryException(504, "xAI " + operation + " timed out.");
                }
                HttpRequest.Builder builder = HttpRequest.newBuilder().uri(uri)
                        .timeout(Duration.ofNanos(remaining))
                        .header("Authorization", "Bearer " + credential);
                HttpRequest request = body == null ? builder.GET().build()
                        : builder.header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build();
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            } finally {
                REQUEST_SLOTS.release();
            }
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw providerFailure(status, operation, response.body());
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null) {
                throw invalidResponse(operation);
            }
            return root;
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid xAI credential or service configuration.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "xAI " + operation + " was interrupted.");
        } catch (HttpTimeoutException exception) {
            throw new LlmModelDiscoveryException(504, "xAI " + operation + " timed out.");
        } catch (JsonProcessingException exception) {
            throw invalidResponse(operation);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(503, "xAI " + operation + " service is unavailable.");
        }
    }

    private LlmModelDiscoveryException providerFailure(int status, String operation, String body) {
        String category = switch (status) {
            case 400 -> invalidApiKey(body) ? "The xAI API key was rejected" : "request or credential rejected";
            case 401, 403 -> "credential or permission rejected";
            case 404 -> "model or endpoint not found";
            case 408, 504 -> "request timed out";
            case 429 -> "quota or rate limit reached";
            default -> status >= 500 ? "service unavailable" : "request rejected";
        };
        int responseStatus = status == 429 ? 429 : status == 408 || status == 504 ? 504
                : status >= 500 ? 503 : 502;
        String message = "LLM provider xai returned HTTP " + status + " during " + operation + ": " + category + ".";
        return status == 400 && "The xAI API key was rejected".equals(category)
                ? new CredentialRejectedException(message) : new LlmModelDiscoveryException(responseStatus, status, message);
    }

    private boolean invalidApiKey(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            return root != null && "Incorrect API key provided. You can obtain an API key from https://console.x.ai."
                    .equals(root.path("error").asText());
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            return false;
        }
    }

    private static void requireCredential(String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "An xAI credential is required.");
        }
    }

    private static boolean validModel(String model) {
        return model != null && model.length() <= 160 && model.matches("[A-Za-z0-9._-]+");
    }

    private static LlmModelDiscoveryException invalidResponse(String operation) {
        return new LlmModelDiscoveryException(502, "xAI " + operation + " returned an invalid response.");
    }
}
