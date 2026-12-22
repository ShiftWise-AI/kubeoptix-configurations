package com.shiftwise.ai.kubeoptix.settings;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

public record AirApiValidationRequest(
        @Schema(description = "Optional unsaved AIR service token. Omit to validate the stored token.")
        String credential) {
}
