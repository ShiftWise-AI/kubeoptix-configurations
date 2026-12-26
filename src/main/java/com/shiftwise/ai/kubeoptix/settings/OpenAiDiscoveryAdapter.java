package com.shiftwise.ai.kubeoptix.settings;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.List;

@ApplicationScoped
class OpenAiDiscoveryAdapter implements LlmDiscoveryAdapter {
    @Inject
    LlmCatalogClient catalogClient;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.openai.models-url", defaultValue = "https://api.openai.com/v1/models")
    String modelsUrl;

    @Inject
    OpenAiModelsValidationService validation;

    public LlmProvider provider() {
        return LlmProvider.OPENAI;
    }

    public List<String> catalog(String credential) {
        return LlmCatalogClient.ids(catalogClient.get(LlmCatalogClient.request(modelsUrl)
                .header("Authorization", "Bearer " + credential).build(), provider()), "data");
    }

    public ValidationOutcome validate(String model, String credential) {
        return LlmDiscoveryAdapter.fromBoolean(!validation.validate(List.of(model), credential).models().isEmpty());
    }

    public int concurrency() {
        return 4;
    }

    public boolean isInconclusive(LlmModelDiscoveryException exception) {
        return LlmDiscoveryAdapter.transportFailure(exception);
    }
}
