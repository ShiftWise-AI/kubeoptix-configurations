package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum LlmProvider {
    OPENAI("openai"),
    GEMINI("gemini"),
    ANTHROPIC("anthropic"),
    XAI("xai"),
    AZURE_OPENAI("azure_openai"),
    CURSOR("cursor"),
    LEGACY("legacy");

    private final String value;

    LlmProvider(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static LlmProvider fromValue(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim().toLowerCase();
        for (LlmProvider provider : values()) {
            if (provider.value.equals(normalized)) {
                return provider;
            }
        }
        if ("google".equals(normalized) || "google_gemini".equals(normalized)) {
            return GEMINI;
        }
        if ("grok".equals(normalized) || "x-ai".equals(normalized) || "x_ai".equals(normalized)) {
            return XAI;
        }
        if ("azure-openai".equals(normalized) || "azure".equals(normalized)) {
            return AZURE_OPENAI;
        }
        if ("cursor-ai".equals(normalized) || "cursor_ai".equals(normalized)) {
            return CURSOR;
        }
        throw new IllegalArgumentException("Unknown LLM provider: " + value);
    }
}
