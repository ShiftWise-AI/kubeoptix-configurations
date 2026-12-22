package com.shiftwise.ai.kubeoptix.settings;

import java.util.List;

public record OpenAiModelsValidationRequest(List<String> models, String credential) {
}
