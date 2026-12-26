package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.util.List;

@ApplicationScoped
class XAiDiscoveryAdapter implements LlmDiscoveryAdapter {
    @Inject
    ObjectMapper mapper;

    @Inject
    LlmCatalogClient catalogClient;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.xai.models-url", defaultValue = "https://api.x.ai/v1/models")
    String modelsUrl;

    @Inject
    XAiModelValidationService validation;

    public LlmProvider provider() {
        return LlmProvider.XAI;
    }

    public List<String> catalog(String credential) {
        return LlmCatalogClient.ids(catalogClient.get(LlmCatalogClient.request(modelsUrl)
                .header("Authorization", "Bearer " + credential).build(), provider(), (status, body) -> {
                    if (status == 400 && XAiModelValidationService.invalidApiKey(mapper, body)) {
                        return new LlmAuthenticationException(status,
                                "LLM provider xai returned HTTP 400 during model discovery. "
                                        + "The xAI API key was rejected; check or replace it in the xAI console.");
                    }
                    return LlmCatalogClient.providerFailure(provider(), status);
                }), "data");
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
}
