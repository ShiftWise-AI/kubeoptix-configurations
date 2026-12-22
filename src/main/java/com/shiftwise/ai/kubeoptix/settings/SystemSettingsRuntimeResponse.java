package com.shiftwise.ai.kubeoptix.settings;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

public record SystemSettingsRuntimeResponse(
        @Schema(description = "Active provider used by the Analyzer.")
        LlmProvider provider,
        @Schema(description = "Active provider model ID.")
        String model,
        @Schema(description = "Provider API base URL, when required.")
        String baseUrl,
        @Schema(description = "Raw provider credential. This endpoint is for the controlled Analyzer runtime path only.")
        String apiKey) {

    public static SystemSettingsRuntimeResponse from(SystemSettings settings) {
        LlmProvider provider = settings.llmProvider == null ? LlmProvider.LEGACY : settings.llmProvider;
        if (provider == LlmProvider.CURSOR) {
            String model = settings.llmModel != null && !settings.llmModel.isBlank()
                    ? settings.llmModel
                    : settings.cursorModel;
            String apiKey = settings.llmApiKey != null && !settings.llmApiKey.isBlank()
                    ? settings.llmApiKey
                    : settings.cursorApiKey;
            return new SystemSettingsRuntimeResponse(provider, model, settings.llmBaseUrl, apiKey);
        }
        return new SystemSettingsRuntimeResponse(provider, settings.llmModel, settings.llmBaseUrl, settings.llmApiKey);
    }
}
