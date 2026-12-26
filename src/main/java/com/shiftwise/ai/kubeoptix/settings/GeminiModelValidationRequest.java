package com.shiftwise.ai.kubeoptix.settings;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public record GeminiModelValidationRequest(String model, String credential) {
}
