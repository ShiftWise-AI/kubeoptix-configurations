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
public class XAiModelValidationService {
    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.xai.responses-url", defaultValue = "https://api.x.ai/v1/responses")
    String responsesUrl;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public boolean validate(String model, String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "An xAI credential is required.");
        }
        if (model == null || model.length() > 160 || !model.matches("[A-Za-z0-9._-]+")) {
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

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(responsesUrl))
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + credential)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) {
                throw new LlmModelDiscoveryException(429, 429, "xAI quota or rate limit reached.");
            }
            if (response.statusCode() == 400 && invalidApiKey(objectMapper, response.body())) {
                throw new LlmAuthenticationException(400, "The xAI API key was rejected.");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new LlmModelDiscoveryException(502, response.statusCode(),
                        "xAI validation failed with HTTP " + response.statusCode()
                                + ". Compatibility could not be confirmed; check the credential, model, account, "
                                + "endpoint and function-calling request.");
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null || !root.isObject()) {
                throw new LlmModelDiscoveryException(502, "xAI returned an invalid response.");
            }
            JsonNode output = root.path("output");
            if ("completed".equals(root.path("status").asText()) && output.isArray()) {
                for (JsonNode item : output) {
                    if ("function_call".equals(item.path("type").asText())
                            && "availability_probe".equals(item.path("name").asText())) {
                        return true;
                    }

                }
            }
            return false;
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid xAI credential or service configuration.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "xAI validation was interrupted.", exception);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(502, "xAI validation failed or returned an invalid response.", exception);
        }
    }

    static boolean invalidApiKey(ObjectMapper mapper, String body) {
        if (body == null) return false;
        try {
            JsonNode error = mapper.readTree(body);
            return error != null && "Incorrect API key provided. You can obtain an API key from https://console.x.ai."
                    .equals(error.path("error").asText());
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            return false;
        }
    }
}
