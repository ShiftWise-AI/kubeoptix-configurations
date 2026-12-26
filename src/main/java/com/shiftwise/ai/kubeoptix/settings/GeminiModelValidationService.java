package com.shiftwise.ai.kubeoptix.settings;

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
import java.time.Duration;
import java.util.List;
import java.util.Map;

@ApplicationScoped
public class GeminiModelValidationService {
    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.gemini.models-url",
            defaultValue = "https://generativelanguage.googleapis.com/v1beta/models")
    String modelsUrl;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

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
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/" + model + ":generateContent"))
                    .timeout(Duration.ofSeconds(30))
                    .header("x-goog-api-key", credential)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) {
                throw new LlmModelDiscoveryException(429, 429, "Gemini quota or rate limit reached.");
            }
            if (response.statusCode() == 400 && invalidApiKey(objectMapper, response.body())) {
                throw new LlmAuthenticationException(400, "The Gemini API key was rejected.");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new LlmModelDiscoveryException(502, response.statusCode(),
                        "Gemini validation failed with HTTP " + response.statusCode()
                                + ". Compatibility could not be confirmed; check the credential, model, account, "
                                + "endpoint and function-calling request.");
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null) {
                throw new LlmModelDiscoveryException(502, "Gemini returned an invalid response.");
            }
            JsonNode candidates = root.path("candidates");
            if (candidates.isArray() && !candidates.isEmpty()) {
                JsonNode candidate = candidates.get(0);
                String finishReason = candidate.path("finishReason").asText();
                if (!"MAX_TOKENS".equals(finishReason) && !"LENGTH".equals(finishReason)) {
                    JsonNode parts = candidate.path("content").path("parts");
                    if (parts.isArray()) {
                        for (JsonNode part : parts) {
                            if ("availability_probe".equals(part.path("functionCall").path("name").asText())) {
                                return true;
                            }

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
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(502, "Gemini validation failed or returned an invalid response.", exception);
        }
    }

    static boolean invalidApiKey(ObjectMapper mapper, String body) {
        if (body == null) return false;
        try {
            JsonNode error = mapper.readTree(body);
            if (error != null && error.path("error").path("details").isArray()) {
                for (JsonNode detail : error.path("error").path("details")) {
                    if ("API_KEY_INVALID".equals(detail.path("reason").asText())) return true;
                }
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            return false;
        }
        return false;
    }
}
