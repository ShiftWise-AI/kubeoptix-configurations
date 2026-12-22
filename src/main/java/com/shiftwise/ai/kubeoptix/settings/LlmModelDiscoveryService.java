package com.shiftwise.ai.kubeoptix.settings;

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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@ApplicationScoped
public class LlmModelDiscoveryService {

    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.openai.models-url", defaultValue = "https://api.openai.com/v1/models")
    String openAiModelsUrl;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.gemini.models-url",
            defaultValue = "https://generativelanguage.googleapis.com/v1beta/models")
    String geminiModelsUrl;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.anthropic.models-url", defaultValue = "https://api.anthropic.com/v1/models")
    String anthropicModelsUrl;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.xai.models-url", defaultValue = "https://api.x.ai/v1/models")
    String xAiModelsUrl;

    @Inject
    CursorSdkService cursorSdkService;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public List<String> discover(LlmProvider provider, String credential) {
        if (provider == null) {
            throw new LlmModelDiscoveryException(400, "provider must be provided");
        }
        if (provider == LlmProvider.LEGACY) {
            throw new LlmModelDiscoveryException(400, "Unknown LLM provider");
        }
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "credential must be provided or configured");
        }
        if (isMaskedCredential(credential)) {
            throw new LlmModelDiscoveryException(400, "A raw credential is required; masked credentials cannot be used.");
        }
        if (provider == LlmProvider.CURSOR) {
            return cursorSdkService.discoverModels(credential);
        }

        HttpRequest request;
        try {
            request = switch (provider) {
                case OPENAI -> bearerRequest(openAiModelsUrl, credential);
                case GEMINI -> HttpRequest.newBuilder()
                        .uri(URI.create(geminiModelsUrl + separator(geminiModelsUrl)
                                + "key=" + URLEncoder.encode(credential, StandardCharsets.UTF_8)))
                        .timeout(Duration.ofSeconds(20))
                        .GET()
                        .build();
                case ANTHROPIC -> HttpRequest.newBuilder()
                        .uri(URI.create(anthropicModelsUrl))
                        .timeout(Duration.ofSeconds(20))
                        .header("x-api-key", credential)
                        .header("anthropic-version", "2023-06-01")
                        .GET()
                        .build();
                case XAI -> bearerRequest(xAiModelsUrl, credential);
                case AZURE_OPENAI -> throw new LlmModelDiscoveryException(400,
                        "Azure OpenAI model discovery is unavailable; configure the deployment name manually.");
                case CURSOR -> throw new LlmModelDiscoveryException(400,
                        "Cursor model discovery must use the Cursor SDK.");
                case LEGACY -> throw new LlmModelDiscoveryException(400, "Unknown LLM provider");
            };
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid provider credential or service configuration");
        }

        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new LlmModelDiscoveryException(502, providerError(provider, response));
            }
            if (response.body() == null || response.body().isBlank()) {
                return List.of();
            }
            try {
                return parseModels(response.body(), provider);
            } catch (IOException exception) {
                throw new LlmModelDiscoveryException(502, "LLM provider returned an invalid model response.",
                        exception);
            }
        } catch (LlmModelDiscoveryException exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "LLM provider model discovery was interrupted", exception);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(502, "Unable to connect to the LLM provider.", exception);
        }
    }

    private String providerError(LlmProvider provider, HttpResponse<String> response) {
        String message = "LLM provider " + provider.value() + " returned HTTP " + response.statusCode()
                + " during model discovery.";
        if (provider == LlmProvider.XAI && response.statusCode() == 400 && response.body() != null) {
            try {
                JsonNode error = objectMapper.readTree(response.body());
                if (error != null && "Incorrect API key provided. You can obtain an API key from https://console.x.ai."
                        .equals(error.path("error").asText())) {
                    return message + " The xAI API key was rejected; check or replace it in the xAI console.";
                }
            } catch (IOException exception) {
                return message;
            }
        }
        return message;
    }

    private HttpRequest bearerRequest(String url, String credential) {
        return HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + credential)
                .GET()
                .build();
    }

    private String separator(String url) {
        return url.contains("?") ? "&" : "?";
    }

    private boolean isMaskedCredential(String credential) {
        String value = credential.trim();
        return "****".equals(value) || "*".repeat(value.length()).equals(value);
    }

    List<String> parseModels(String body, LlmProvider provider) throws IOException {
        JsonNode root = objectMapper.readTree(body);
        if (root == null || root.isNull()) {
            throw new IOException("Invalid model response");
        }

        Set<String> models = new LinkedHashSet<>();
        JsonNode array = root.isArray() ? root
                : root.has("data") ? root.get("data")
                : root.has("models") ? root.get("models")
                : null;
        if (array == null || !array.isArray()) {
            throw new IOException("Invalid model response");
        }

        for (JsonNode item : array) {
            String model;
            if (item.isTextual()) {
                model = item.asText();
            } else if (provider == LlmProvider.GEMINI && item.has("name")) {
                model = item.get("name").asText();
                if (model.startsWith("models/")) {
                    model = model.substring("models/".length());
                }
            } else if (item.has("id")) {
                model = item.get("id").asText();
            } else if (item.has("name")) {
                model = item.get("name").asText();
            } else {
                model = null;
            }
            if (model != null && !model.isBlank()) {
                models.add(model.trim());
            }
        }
        return new ArrayList<>(models);
    }
}
