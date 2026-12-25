package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;

@JsonIgnoreProperties(ignoreUnknown = false)
public record SystemSettingsRequest(
        @Schema(description = "Default language as a BCP 47 language tag.", example = "pt-BR",
                pattern = "^[A-Za-z]{2,8}(-[A-Za-z0-9]{1,8})*$")
        String language,
        @Schema(description = "Cursor API key used by integrations.", example = "cursor-api-key")
        String cursorApiKey,
        @Schema(description = "Cursor model name.", example = "gpt-4.1")
        String cursorModel,
        @Schema(description = "External LLM provider API key.", example = "llm-api-key")
        String llmApiKey,
        @Schema(description = "External LLM provider model name.", example = "llama-3.3-70b")
        String llmModel,
        @Schema(description = "External LLM provider API base URL. Required for Azure OpenAI.",
                example = "https://resource-name.openai.azure.com")
        String llmBaseUrl,
        @Schema(description = "Active external LLM provider.", example = "openai",
                enumeration = { "openai", "gemini", "anthropic", "xai", "azure_openai", "cursor" })
        @JsonAlias({ "provider", "activeProvider", "activeLlmProvider" })
        LlmProvider llmProvider,
        @Schema(description = "Credential mutation action. SET/ROTATE require llmApiKey; CLEAR removes it.",
                enumeration = { "set", "clear", "rotate" })
        @JsonAlias("llmCredentialAction")
        LlmCredentialAction llmCredentialAction,
        @Schema(description = "Settings activation status.", example = "active", enumeration = { "active", "inactive" })
        SettingsStatus status,
        @Schema(description = "Default extraction method.", example = "llm", enumeration = { "ml", "llm" })
        ExtractionMethod defaultExtractionMethod,
        @Schema(implementation = Boolean.class, type = SchemaType.BOOLEAN, description = "Anonymize application logs after collection. Omitted or null preserves the saved value; defaults to true on creation.",
                defaultValue = "true", example = "true")
        JsonNode anonymizeApplicationLogs) {

    public SystemSettingsRequest(
            String language,
            String cursorApiKey,
            String cursorModel,
            String llmApiKey,
            String llmModel,
            SettingsStatus status,
            ExtractionMethod defaultExtractionMethod) {
        this(language, cursorApiKey, cursorModel, llmApiKey, llmModel, null, null, null, status,
                defaultExtractionMethod, null);
    }
}