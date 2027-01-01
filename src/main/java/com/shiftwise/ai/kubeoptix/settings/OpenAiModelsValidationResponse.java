package com.shiftwise.ai.kubeoptix.settings;

import io.quarkus.runtime.annotations.RegisterForReflection;
import java.util.List;

@RegisterForReflection
public record OpenAiModelsValidationResponse(List<String> models, int checked, int inconclusive) {
}
