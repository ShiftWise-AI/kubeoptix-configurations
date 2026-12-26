package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.annotation.JsonAlias;
import io.quarkus.runtime.annotations.RegisterForReflection;
import java.util.List;

@RegisterForReflection
public record OpenAiModelsValidationRequest(List<String> models, String credential,
        @JsonAlias("llmBaseUrl") String baseUrl) {
    public OpenAiModelsValidationRequest(List<String> models, String credential) {
        this(models, credential, null);
    }
}
