package com.shiftwise.ai.kubeoptix.settings;

class LlmAuthenticationException extends LlmModelDiscoveryException {
    LlmAuthenticationException(int providerStatus, String message) {
        super(502, providerStatus, message);
    }
}
