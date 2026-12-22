package com.shiftwise.ai.kubeoptix.settings;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

public record AirApiCredentialStatus(
        @Schema(description = "Whether an AIR service token is configured.", example = "true")
        boolean configured,
        @Schema(description = "Fixed mask; no part of the AIR token is exposed.", example = "********")
        String masked) {

    public static AirApiCredentialStatus from(String token) {
        return token == null || token.isBlank()
                ? new AirApiCredentialStatus(false, null)
                : new AirApiCredentialStatus(true, "********");
    }
}
