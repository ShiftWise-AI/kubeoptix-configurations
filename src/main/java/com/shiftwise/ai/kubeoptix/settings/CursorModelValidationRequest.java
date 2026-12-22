package com.shiftwise.ai.kubeoptix.settings;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

public record CursorModelValidationRequest(
        @Schema(description = "Cursor SDK model ID.", example = "composer-1")
        String model,
        @Schema(description = "Optional Cursor credential. The stored credential is used when omitted.")
        String credential) {
}
