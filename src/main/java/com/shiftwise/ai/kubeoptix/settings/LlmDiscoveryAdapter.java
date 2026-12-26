package com.shiftwise.ai.kubeoptix.settings;

import java.io.IOException;
import java.util.List;

interface LlmDiscoveryAdapter {
    enum ValidationOutcome { CONFIRMED, UNAVAILABLE, INCONCLUSIVE }

    LlmProvider provider();

    List<String> catalog(String credential);

    ValidationOutcome validate(String model, String credential);

    static ValidationOutcome fromBoolean(boolean confirmed) {
        return confirmed ? ValidationOutcome.CONFIRMED : ValidationOutcome.INCONCLUSIVE;
    }

    default int concurrency() {
        return 1;
    }

    boolean isInconclusive(LlmModelDiscoveryException exception);

    static boolean transportFailure(LlmModelDiscoveryException exception) {
        return exception.providerStatusCode() == 0 && exception.getCause() instanceof IOException;
    }
}
