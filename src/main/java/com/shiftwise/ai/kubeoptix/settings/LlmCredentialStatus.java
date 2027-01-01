package com.shiftwise.ai.kubeoptix.settings;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

public record LlmCredentialStatus(
        @Schema(description = "Whether an active provider credential is configured.", example = "true")
        boolean configured,
        @Schema(description = "Masked credential for display only.", example = "********")
        String masked) {

    public static LlmCredentialStatus from(String apiKey) {
        if (apiKey == null || apiKey.isBlank()) {
            return new LlmCredentialStatus(false, null);
        }
        return new LlmCredentialStatus(true, mask(apiKey));
    }

    private static String mask(String apiKey) {
        int length = apiKey.length();
        if (length <= 4) {
            return "****";
        }
        return "****" + apiKey.substring(length - 4);
    }
}
