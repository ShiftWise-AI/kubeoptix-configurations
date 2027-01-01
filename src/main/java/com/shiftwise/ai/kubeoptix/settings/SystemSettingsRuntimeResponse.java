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
        String baseUrl = switch (provider) {
            case XAI -> XAiModelValidationService.normalizeBaseUrl(settings.llmBaseUrl);
            case OPENAI -> OpenAiModelsValidationService.normalizeBaseUrl(settings.llmBaseUrl);
            default -> settings.llmBaseUrl;
        };
        return new SystemSettingsRuntimeResponse(provider, settings.llmModel, baseUrl, settings.llmApiKey);
    }
}
