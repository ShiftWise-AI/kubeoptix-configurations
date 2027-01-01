package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.quarkus.runtime.annotations.RegisterForReflection;

import java.util.List;
import java.util.Locale;

@RegisterForReflection
@JsonInclude(JsonInclude.Include.NON_NULL)
record GeminiGenerateContentRequest(List<GeminiContent> contents, GeminiGenerationConfig generationConfig) {
    static GeminiGenerateContentRequest forModel(String modelId) {
        return new GeminiGenerateContentRequest(payloadContents(), new GeminiGenerationConfig(16,
                thinkingConfig(modelId)));
    }

    static GeminiGenerateContentRequest withoutThinking() {
        return new GeminiGenerateContentRequest(payloadContents(), new GeminiGenerationConfig(16, null));
    }

    private static List<GeminiContent> payloadContents() {
        return List.of(new GeminiContent("user", List.of(new GeminiPart("ping"))));
    }

    private static GeminiThinkingConfig thinkingConfig(String modelId) {
        String normalized = modelId.toLowerCase(Locale.ROOT);
        if (normalized.contains("carbon")) {
            return null;
        }
        if (normalized.contains("gemini-3")
                || normalized.contains("gemini-4")
                || normalized.contains("gemini-helium")) {
            return new GeminiThinkingConfig("LOW", null);
        }
        if (normalized.contains("gemini-2.5-flash")) {
            return new GeminiThinkingConfig(null, 0);
        }
        return null;
    }
}

@RegisterForReflection
@JsonInclude(JsonInclude.Include.NON_NULL)
record GeminiContent(String role, List<GeminiPart> parts) {
}

@RegisterForReflection
@JsonInclude(JsonInclude.Include.NON_NULL)
record GeminiPart(String text) {
}

@RegisterForReflection
@JsonInclude(JsonInclude.Include.NON_NULL)
record GeminiGenerationConfig(int maxOutputTokens, GeminiThinkingConfig thinkingConfig) {
}

@RegisterForReflection
@JsonInclude(JsonInclude.Include.NON_NULL)
record GeminiThinkingConfig(String thinkingLevel, Integer thinkingBudget) {
}
