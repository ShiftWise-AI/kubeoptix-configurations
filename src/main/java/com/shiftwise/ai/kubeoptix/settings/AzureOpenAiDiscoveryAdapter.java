package com.shiftwise.ai.kubeoptix.settings;

import jakarta.enterprise.context.ApplicationScoped;

import java.util.List;

@ApplicationScoped
class AzureOpenAiDiscoveryAdapter implements LlmDiscoveryAdapter {
    public LlmProvider provider() {
        return LlmProvider.AZURE_OPENAI;
    }

    public List<String> catalog(String credential) {
        throw new LlmModelDiscoveryException(400,
                "Azure OpenAI model discovery is unavailable; configure the deployment name manually.");
    }

    public ValidationOutcome validate(String model, String credential) {
        throw new LlmModelDiscoveryException(400, "Azure OpenAI model discovery is unavailable.");
    }

    public boolean isInconclusive(LlmModelDiscoveryException exception) {
        return false;
    }
}
