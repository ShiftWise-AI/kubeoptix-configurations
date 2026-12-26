package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@ApplicationScoped
class GeminiDiscoveryAdapter implements LlmDiscoveryAdapter {
    @Inject
    ObjectMapper mapper;

    @Inject
    LlmCatalogClient catalogClient;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.gemini.models-url",
            defaultValue = "https://generativelanguage.googleapis.com/v1beta/models")
    String modelsUrl;

    @Inject
    GeminiModelValidationService validation;

    public LlmProvider provider() {
        return LlmProvider.GEMINI;
    }

    public List<String> catalog(String credential) {
        Set<String> models = new LinkedHashSet<>();
        Set<String> tokens = new LinkedHashSet<>();
        String token = null;
        do {
            JsonNode root = catalogClient.get(LlmCatalogClient.request(
                            LlmCatalogClient.pageUrl(modelsUrl, "pageToken", token))
                    .header("x-goog-api-key", credential).build(), provider(), (status, body) ->
                            status == 400 && GeminiModelValidationService.invalidApiKey(mapper, body)
                                    ? new LlmAuthenticationException(status, "The Gemini API key was rejected.")
                                    : LlmCatalogClient.providerFailure(provider(), status));
            JsonNode array = root.path("models");
            if (!array.isArray()) {
                throw new LlmModelDiscoveryException(502, "Gemini returned an invalid model response.");
            }
            for (JsonNode item : array) {
                JsonNode name = item.path("name");
                if (!name.isTextual() || name.asText().isBlank()) {
                    throw new LlmModelDiscoveryException(502, "Gemini returned an invalid model response.");
                }
                String id = name.asText().trim();
                if (id.startsWith("models/")) {
                    id = id.substring("models/".length());
                }
                if (supportsAnalyzer(item, id)) {
                    models.add(id);
                }
            }
            JsonNode next = root.path("nextPageToken");
            if (next.isMissingNode() || next.isNull() || next.isTextual() && next.asText().isBlank()) {
                break;
            }
            if (!next.isTextual() || !tokens.add(next.asText())) {
                throw new LlmModelDiscoveryException(502, "Gemini returned invalid pagination.");
            }
            token = next.asText();
        } while (true);
        return List.copyOf(models);
    }

    public ValidationOutcome validate(String model, String credential) {
        return LlmDiscoveryAdapter.fromBoolean(validation.validate(model, credential));
    }

    public boolean isInconclusive(LlmModelDiscoveryException exception) {
        if (exception instanceof LlmAuthenticationException) {
            return false;
        }
        int status = exception.providerStatusCode();
        return status == 400 || status == 404 || status == 429 || status >= 500 && status < 600
                || LlmDiscoveryAdapter.transportFailure(exception);
    }

    private boolean supportsAnalyzer(JsonNode item, String id) {
        String normalized = id.toLowerCase(Locale.ROOT);
        if (List.of("embedding", "aqa", "imagen", "veo", "tts", "audio", "whisper", "robotics")
                .stream().anyMatch(normalized::contains)) {
            return false;
        }
        JsonNode methods = item.path("supportedGenerationMethods");
        if (!methods.isArray()) {
            return false;
        }
        boolean generation = false;
        for (JsonNode method : methods) {
            generation |= "generateContent".equals(method.asText());
        }
        JsonNode limit = item.get("inputTokenLimit");
        return generation && (limit == null || limit.isNumber() && limit.asInt() >= 32768);
    }
}
