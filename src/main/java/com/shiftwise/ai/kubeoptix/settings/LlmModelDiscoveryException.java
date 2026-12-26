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

    public String category() {
        if (this instanceof LlmAuthenticationException || providerStatusCode == 401 || providerStatusCode == 403) {
            return "authentication";
        }
        if (statusCode == 504 || getCause() instanceof java.net.http.HttpTimeoutException) {
            return "timeout";
        }
        if (providerStatusCode == 429) {
            return "quota";
        }
        if (getCause() instanceof com.fasterxml.jackson.core.JsonProcessingException
                || statusCode == 502 && providerStatusCode == 0 && getCause() == null) {
            return "invalid_response";
        }
        if (statusCode == 400 && providerStatusCode == 0) {
            return "configuration";
        }
        return providerStatusCode == 0 ? "transport" : "provider";
    }
}
