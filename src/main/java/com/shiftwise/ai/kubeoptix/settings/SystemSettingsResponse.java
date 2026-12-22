package com.shiftwise.ai.kubeoptix.settings;

import java.time.LocalDateTime;
import java.util.UUID;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

public record SystemSettingsResponse(
    @Schema(description = "System settings unique identifier.", example = "7a0c6a7a-01b7-4da8-8c8a-d4389f693d78")
        UUID id,
    @Schema(description = "Default language as a BCP 47 language tag.", example = "pt-BR")
    String language,
    @Schema(description = "Cursor API key used by integrations.", example = "cursor-api-key")
        String cursorApiKey,
    @Schema(description = "Cursor model name.", example = "gpt-4.1")
        String cursorModel,
    @Schema(description = "External LLM provider API key.", example = "llm-api-key")
        String llmApiKey,
    @Schema(description = "External LLM provider model name.", example = "llama-3.3-70b")
        String llmModel,
    @Schema(description = "External LLM provider API base URL. Azure OpenAI uses its resource endpoint.",
            example = "https://resource-name.openai.azure.com")
        String llmBaseUrl,
    @Schema(description = "Active external LLM provider. LEGACY identifies records awaiting provider selection.",
            example = "openai")
        LlmProvider llmProvider,
    @Schema(description = "Masked credential status for the active provider.")
        LlmCredentialStatus llmCredential,
    @Schema(description = "Whether the AIR service token is configured. Its value is never returned.")
        AirApiCredentialStatus airApiCredential,
    @Schema(description = "Settings activation status.", example = "active")
        SettingsStatus status,
    @Schema(description = "Default extraction method.", example = "llm")
        ExtractionMethod defaultExtractionMethod,
    @Schema(description = "Indicates whether a logo image is stored. Use /system-settings/logo to download it.", example = "true")
        boolean hasLogo,
    @Schema(description = "Record creation timestamp.", example = "2026-08-22T21:30:00")
        LocalDateTime createdAt) {

    public static SystemSettingsResponse from(SystemSettings settings) {
        LlmProvider provider = settings.llmProvider == null ? LlmProvider.LEGACY : settings.llmProvider;
        return new SystemSettingsResponse(
                settings.id,
                settings.language,
                settings.cursorApiKey == null || settings.cursorApiKey.isBlank()
                        ? null
                        : "****",
                settings.cursorModel,
                null,
                settings.llmModel,
                settings.llmBaseUrl,
                provider,
                LlmCredentialStatus.from(settings.llmApiKey),
                AirApiCredentialStatus.from(settings.airApiKey),
                settings.status,
                settings.defaultExtractionMethod,
                settings.logo != null && settings.logo.length > 0,
                settings.createdAt);
    }

    public SystemSettingsResponse(
            UUID id,
            String language,
            String cursorApiKey,
            String cursorModel,
            String llmApiKey,
            String llmModel,
            SettingsStatus status,
            ExtractionMethod defaultExtractionMethod,
            boolean hasLogo,
            LocalDateTime createdAt) {
        this(id, language, cursorApiKey == null || cursorApiKey.isBlank() ? null : "****",
                cursorModel, null, llmModel, null, LlmProvider.LEGACY,
                LlmCredentialStatus.from(llmApiKey), AirApiCredentialStatus.from(null), status,
                defaultExtractionMethod, hasLogo, createdAt);
    }
}