package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
@JsonInclude(JsonInclude.Include.NON_NULL)
public record GeminiModelValidationRequest(String model, String credential) {
}
