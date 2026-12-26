package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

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

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    Duration requestTimeout = Duration.ofSeconds(30);

    public boolean validate(String model, String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "A Gemini credential is required.");
        }
        if (model == null || model.length() > 160 || !model.matches("[A-Za-z0-9._-]+")) {
            throw new LlmModelDiscoveryException(400, "A valid Gemini model ID is required.");
        }

        Map<String, Object> function = Map.of(
                "name", "availability_probe",
                "description", "Confirm that function calling works.",
                "parameters", Map.of(
                        "type", "OBJECT",
                        "properties", Map.of("status", Map.of("type", "STRING")),
                        "required", List.of("status")));
        Map<String, Object> body = Map.of(
                "contents", List.of(Map.of("role", "user", "parts",
                        List.of(Map.of("text", "Call availability_probe with status ok.")))),
                "tools", List.of(Map.of("functionDeclarations", List.of(function))),
                "toolConfig", Map.of("functionCallingConfig",
                        Map.of("mode", "ANY", "allowedFunctionNames", List.of("availability_probe"))),
                "generationConfig", Map.of("maxOutputTokens", 1024));

        try {
            String base = modelsUrl.endsWith("/") ? modelsUrl.substring(0, modelsUrl.length() - 1) : modelsUrl;
            long start = System.nanoTime();
            if (!REQUEST_SLOTS.tryAcquire(requestTimeout.toNanos(), TimeUnit.NANOSECONDS)) {
                throw new LlmModelDiscoveryException(504, "Gemini validation timed out waiting for capacity.");
            }
            HttpResponse<String> response;
            try {
                long remaining = requestTimeout.toNanos() - (System.nanoTime() - start);
                if (remaining <= 0) {
                    throw new LlmModelDiscoveryException(504, "Gemini validation timed out waiting for capacity.");
                }
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(base + "/" + model + ":generateContent"))
                        .timeout(Duration.ofNanos(remaining))
                        .header("x-goog-api-key", credential)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                        .build();
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            } finally {
                REQUEST_SLOTS.release();
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw providerFailure(response.statusCode(), "validation", response.body(), objectMapper);
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null || !root.isObject() || !root.path("candidates").isArray()
                    || root.path("candidates").isEmpty()) {
                throw new LlmModelDiscoveryException(502, "Gemini returned an invalid response.");
            }
            JsonNode candidates = root.path("candidates");
            if (candidates.isArray() && !candidates.isEmpty()) {
                JsonNode candidate = candidates.get(0);
                String finishReason = candidate.path("finishReason").asText();
                if (!"MAX_TOKENS".equals(finishReason) && !"LENGTH".equals(finishReason)) {
                    JsonNode parts = candidate.path("content").path("parts");
                    if (!parts.isArray() || parts.isEmpty()) {
                        throw new LlmModelDiscoveryException(502, "Gemini returned an invalid response.");
                    }
                    for (JsonNode part : parts) {
                        if (!part.isObject()
                                || !(part.path("text").isTextual()
                                || part.path("functionCall").path("name").isTextual())) {
                            throw new LlmModelDiscoveryException(502, "Gemini returned an invalid response.");
                        }
                        if ("availability_probe".equals(part.path("functionCall").path("name").asText())) {
                            return true;
                        }
                    }
                }
            }
            return false;
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid Gemini credential or service configuration.", exception);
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

    static LlmModelDiscoveryException providerFailure(int status, String operation, String body, ObjectMapper mapper) {
        int responseStatus = status == 429 ? 429 : status >= 500 ? 503 : 502;
        String category = switch (status) {
            case 401, 403 -> "credential or permission rejected";
            case 400 -> invalidApiKey(body, mapper) ? "credential rejected" : "request rejected";
            case 429 -> "quota or rate limit reached";
            default -> status >= 500 ? "service unavailable" : "request rejected";
        };
        return new LlmModelDiscoveryException(responseStatus, status,
                "Gemini " + operation + " failed: " + category + " (HTTP " + status + ").");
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
