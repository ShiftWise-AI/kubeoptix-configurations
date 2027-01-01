package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum LlmCredentialAction {
    SET("set"),
    CLEAR("clear"),
    ROTATE("rotate");

    private final String value;

    LlmCredentialAction(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static LlmCredentialAction fromValue(String value) {
        if (value == null) {
            return null;
        }
        for (LlmCredentialAction action : values()) {
            if (action.value.equals(value.trim().toLowerCase())) {
                return action;
            }
        }
        throw new IllegalArgumentException("Unknown credential action: " + value);
    }
}
