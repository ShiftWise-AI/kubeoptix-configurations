package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@ApplicationScoped
class AnthropicDiscoveryAdapter implements LlmDiscoveryAdapter {
    @Inject
    LlmCatalogClient catalogClient;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.anthropic.models-url", defaultValue = "https://api.anthropic.com/v1/models")
    String modelsUrl;

    @Inject
    AnthropicModelValidationService validation;

    public LlmProvider provider() {
        return LlmProvider.ANTHROPIC;
    }

    public List<String> catalog(String credential) {
        Set<String> models = new LinkedHashSet<>();
        Set<String> tokens = new LinkedHashSet<>();
        String token = null;
        do {
            JsonNode root = catalogClient.get(LlmCatalogClient.request(
                            LlmCatalogClient.pageUrl(modelsUrl, "after_id", token))
                    .header("x-api-key", credential).header("anthropic-version", "2023-06-01").build(), provider());
            models.addAll(LlmCatalogClient.ids(root, "data"));
            JsonNode hasMore = root.path("has_more");
            if (!hasMore.isMissingNode() && !hasMore.isBoolean()) {
                throw new LlmModelDiscoveryException(502, "Anthropic returned invalid pagination.");
            }
            if (!hasMore.asBoolean(false)) {
                break;
            }
            JsonNode next = root.path("last_id");
            if (!next.isTextual() || next.asText().isBlank() || !tokens.add(next.asText())) {
                throw new LlmModelDiscoveryException(502, "Anthropic returned invalid pagination.");
            }
            token = next.asText();
        } while (true);
        return List.copyOf(models);
    }

    public ValidationOutcome validate(String model, String credential) {
        return LlmDiscoveryAdapter.fromBoolean(validation.validate(model, credential));
    }

    public boolean isInconclusive(LlmModelDiscoveryException exception) {
        int status = exception.providerStatusCode();
        return status == 400 || status == 404 || status == 429 || status >= 500 && status < 600
                || LlmDiscoveryAdapter.transportFailure(exception);
    }
}
