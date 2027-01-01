package com.shiftwise.ai.kubeoptix.settings;

public class LlmModelDiscoveryException extends RuntimeException {

    private final int statusCode;
    private final int providerStatusCode;

    public LlmModelDiscoveryException(int statusCode, String message) {
        this(statusCode, 0, message, null);
    }

    public LlmModelDiscoveryException(int statusCode, int providerStatusCode, String message) {
        this(statusCode, providerStatusCode, message, null);
    }

    private LlmModelDiscoveryException(int statusCode, int providerStatusCode, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.providerStatusCode = providerStatusCode;
    }

    public LlmModelDiscoveryException(int statusCode, String message, Throwable cause) {
        this(statusCode, 0, message, cause);
    }

    public int statusCode() {
        return statusCode;
    }

    public int providerStatusCode() {
        return providerStatusCode;
    }
}
