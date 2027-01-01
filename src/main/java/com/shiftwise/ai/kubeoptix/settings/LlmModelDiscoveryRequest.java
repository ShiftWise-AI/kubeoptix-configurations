package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.quarkus.runtime.annotations.RegisterForReflection;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

@JsonIgnoreProperties(ignoreUnknown = false)
@RegisterForReflection
public record LlmModelDiscoveryRequest(
        @Schema(description = "LLM provider.", example = "openai")
        @JsonAlias({ "llmProvider", "providerName", "activeProvider" })
        LlmProvider provider,
        @Schema(description = "Optional provider credential. Stored credentials are used when omitted.", example = "sk-...")
        @JsonAlias({ "apiKey", "llmApiKey", "token" })
        String credential,
        @Schema(description = "Optional OpenAI or xAI API base URL.")
        @JsonAlias("llmBaseUrl")
        String baseUrl) {
    public LlmModelDiscoveryRequest(LlmProvider provider, String credential) {
        this(provider, credential, null);
    }
}
