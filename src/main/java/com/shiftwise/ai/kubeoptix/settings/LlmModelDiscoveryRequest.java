package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

@JsonIgnoreProperties(ignoreUnknown = false)
public record LlmModelDiscoveryRequest(
        @Schema(description = "LLM provider.", example = "openai")
        @JsonAlias({ "llmProvider", "providerName", "activeProvider" })
        LlmProvider provider,
        @Schema(description = "Optional provider credential. Stored credentials are used when omitted.", example = "sk-...")
        @JsonAlias({ "apiKey", "llmApiKey", "token" })
        String credential) {
}
