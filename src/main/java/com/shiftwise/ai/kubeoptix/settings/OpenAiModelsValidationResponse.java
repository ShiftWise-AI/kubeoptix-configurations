package com.shiftwise.ai.kubeoptix.settings;

import java.util.List;

public record OpenAiModelsValidationResponse(List<String> models, int checked, int inconclusive) {
}
