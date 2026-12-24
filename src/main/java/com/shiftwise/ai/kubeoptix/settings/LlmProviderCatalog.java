package com.shiftwise.ai.kubeoptix.settings;

import java.util.List;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

public record LlmProviderCatalog(
        @Schema(description = "Provider identifier.")
        LlmProvider provider,
        @Schema(description = "Whether the service currently provides catalog discovery.")
        boolean discoveryAvailable,
        @Schema(description = "Whether an explicit model ID or deployment name is accepted.")
        boolean manualModelAllowed,
        @Schema(description = "Starter model IDs, not an account-access or entitlement check.")
        List<String> examples) {

    public static LlmProviderCatalog forProvider(LlmProvider provider) {
        return switch (provider) {
            case OPENAI -> new LlmProviderCatalog(provider, true, true,
                    List.of("gpt-4.1", "gpt-4o"));
            case GEMINI -> new LlmProviderCatalog(provider, true, true,
                    List.of("gemini-2.5-pro", "gemini-2.5-flash"));
            case ANTHROPIC -> new LlmProviderCatalog(provider, true, true,
                    List.of("claude-sonnet-4-20250514"));
            case XAI -> new LlmProviderCatalog(provider, true, true,
                    List.of("grok-3", "grok-3-mini"));
            case AZURE_OPENAI -> new LlmProviderCatalog(provider, false, false, List.of());
            case CURSOR -> new LlmProviderCatalog(provider, false, false, List.of());
            case LEGACY -> new LlmProviderCatalog(provider, false, true, List.of());
        };
    }

    public static List<LlmProviderCatalog> all() {
        return List.of(
                forProvider(LlmProvider.OPENAI),
                forProvider(LlmProvider.GEMINI),
                forProvider(LlmProvider.ANTHROPIC),
                forProvider(LlmProvider.XAI),
                forProvider(LlmProvider.AZURE_OPENAI),
                forProvider(LlmProvider.CURSOR));
    }
}
