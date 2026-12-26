package com.shiftwise.ai.kubeoptix.settings;

import jakarta.enterprise.context.ApplicationScoped;

import java.util.List;

@ApplicationScoped
class CursorDiscoveryAdapter implements LlmDiscoveryAdapter {
    public LlmProvider provider() {
        return LlmProvider.CURSOR;
    }

    public List<String> catalog(String credential) {
        throw new LlmModelDiscoveryException(400,
                "Cursor model discovery is unavailable; configure the Cursor model manually. "
                        + "The existing Cursor integration is not assumed to be an OpenAI-compatible API.");
    }

    public ValidationOutcome validate(String model, String credential) {
        throw new LlmModelDiscoveryException(400, "Cursor model discovery is unavailable.");
    }

    public boolean isInconclusive(LlmModelDiscoveryException exception) {
        return false;
    }
}
