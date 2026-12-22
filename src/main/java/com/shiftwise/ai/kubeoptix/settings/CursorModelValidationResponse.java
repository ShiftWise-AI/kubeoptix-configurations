package com.shiftwise.ai.kubeoptix.settings;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

public record CursorModelValidationResponse(
        @Schema(description = "Whether a completed Cursor model request was confirmed.")
        boolean valid,
        @Schema(description = "Whether the request was unconfirmed, interrupted, or inconclusive.")
        boolean inconclusive) {
}
