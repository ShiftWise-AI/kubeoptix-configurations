package com.shiftwise.ai.kubeoptix.settings;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

public record AirApiValidationResponse(
        @Schema(description = "Authentication outcome; does not establish data-scope entitlement.",
                enumeration = { "authenticated", "unauthorized", "forbidden", "upstream_error", "unreachable" })
        String status,
        @Schema(description = "AIR HTTP response status, present for upstream errors.")
        Integer upstreamStatus) {
}
