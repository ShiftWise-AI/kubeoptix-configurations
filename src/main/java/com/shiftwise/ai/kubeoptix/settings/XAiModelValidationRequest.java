package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.annotation.JsonAlias;
import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public record XAiModelValidationRequest(String model, String credential, @JsonAlias("llmBaseUrl") String baseUrl) {
    public XAiModelValidationRequest(String model, String credential) {
        this(model, credential, null);
    }
}
