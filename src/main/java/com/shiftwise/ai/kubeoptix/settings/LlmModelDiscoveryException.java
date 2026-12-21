package com.shiftwise.ai.kubeoptix.settings;

public class LlmModelDiscoveryException extends RuntimeException {

    private final int statusCode;

    public LlmModelDiscoveryException(int statusCode, String message) {
        super(message);
        this.statusCode = statusCode;
    }

    public LlmModelDiscoveryException(int statusCode, String message, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }
}
