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
public class AnthropicModelValidationService {
    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.anthropic.messages-url",
            defaultValue = "https://api.anthropic.com/v1/messages")
    String messagesUrl;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public boolean validate(String model, String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "An Anthropic credential is required.");
        }
        if (model == null || model.length() > 160 || !model.matches("[A-Za-z0-9._-]+")) {
            throw new LlmModelDiscoveryException(400, "A valid Anthropic model ID is required.");
        }

        Map<String, Object> tool = Map.of(
                "name", "availability_probe",
                "description", "Confirm that tool calling works.",
                "input_schema", Map.of(
                        "type", "object",
                        "properties", Map.of("status", Map.of("type", "string")),
                        "required", List.of("status")));
        Map<String, Object> body = Map.of(
                "model", model,
                "max_tokens", 1024,
                "messages", List.of(Map.of("role", "user", "content", "Call availability_probe with status ok.")),
                "tools", List.of(tool),
                "tool_choice", Map.of("type", "tool", "name", "availability_probe"));

        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(messagesUrl))
                    .timeout(Duration.ofSeconds(30))
                    .header("x-api-key", credential)
                    .header("anthropic-version", "2023-06-01")
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 429) {
                throw new LlmModelDiscoveryException(429, 429, "Anthropic quota or rate limit reached.");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new LlmModelDiscoveryException(502, response.statusCode(),
                        "Anthropic validation failed with HTTP " + response.statusCode()
                                + ". Compatibility could not be confirmed; check the credential, model, account, "
                                + "endpoint and tool-calling request.");
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null || !root.isObject()) {
                throw new LlmModelDiscoveryException(502, "Anthropic returned an invalid response.");
            }
            JsonNode content = root.path("content");
            if ("tool_use".equals(root.path("stop_reason").asText()) && content.isArray()) {
                for (JsonNode part : content) {
                    if ("tool_use".equals(part.path("type").asText())
                            && "availability_probe".equals(part.path("name").asText())) {
                        return true;
                    }
                }
            }
            return false;
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid Anthropic credential or service configuration.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "Anthropic validation was interrupted.", exception);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(502, "Anthropic validation failed or returned an invalid response.", exception);
        }
    }
}
