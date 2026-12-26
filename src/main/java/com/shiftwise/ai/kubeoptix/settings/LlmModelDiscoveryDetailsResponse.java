package com.shiftwise.ai.kubeoptix.settings;

import io.quarkus.runtime.annotations.RegisterForReflection;

import java.util.List;

@RegisterForReflection
public record LlmModelDiscoveryDetailsResponse(
        LlmProvider provider,
        List<String> models,
        int checked,
        int inconclusive,
        int notStarted,
        String state,
        String reason) {

    static LlmModelDiscoveryDetailsResponse from(LlmProvider provider, LlmModelDiscoveryService.DiscoveryResult result) {
        int inconclusive = result.inconclusive() - result.notStarted();
        String state = result.models().isEmpty() ? "unconfirmed"
                : result.inconclusive() > 0 ? "partial" : "complete";
        String reason = result.deadlineReached() ? "deadline"
                : result.checked() == 0 ? "empty_catalog"
                : result.models().isEmpty() ? "no_confirmation"
                : inconclusive > 0 ? "inconclusive_checks" : null;
        return new LlmModelDiscoveryDetailsResponse(provider, result.models(), result.checked(), inconclusive,
                result.notStarted(), state, reason);
    }
}
