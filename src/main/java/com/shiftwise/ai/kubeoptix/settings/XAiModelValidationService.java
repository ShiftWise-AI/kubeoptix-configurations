package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@ApplicationScoped
public class XAiModelValidationService {
    static final int MAX_CONCURRENT_REQUESTS = 4;
    static final Semaphore REQUEST_SLOTS = new Semaphore(MAX_CONCURRENT_REQUESTS);
    private static final String DEFAULT_BASE_URL = "https://api.x.ai/v1";

    @Inject
    ObjectMapper objectMapper;

    @ConfigProperty(name = "kubeoptix.llm.xai.base-url")
    Optional<String> configuredBaseUrl = Optional.empty();

    @ConfigProperty(name = "kubeoptix.llm.xai.models-url")
    Optional<String> modelsUrl = Optional.empty();

    @ConfigProperty(name = "kubeoptix.llm.xai.responses-url")
    Optional<String> responsesUrl = Optional.empty();

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    Duration discoveryTimeout = Duration.ofSeconds(15);
    Duration validationTimeout = Duration.ofSeconds(15);

    @RegisterForReflection
    record ChatMessage(String role, String content) {}

    @RegisterForReflection
    record ChatRequest(String model, List<ChatMessage> messages,
            @com.fasterxml.jackson.annotation.JsonProperty("max_tokens") int maxTokens) {}

    public LlmModelDiscoveryService.DiscoveryResult discover(String credential) {
        return discover(credential, null);
    }

    public LlmModelDiscoveryService.DiscoveryResult discover(String credential, String baseUrl) {
        requireCredential(credential);
        JsonNode root = send(endpoint(baseUrl, "/models", modelsUrl), credential, null, discoveryTimeout,
                "model discovery");
        if (!root.isObject() || !root.path("data").isArray()) {
            throw invalidResponse("model discovery");
        }
        Set<String> models = new LinkedHashSet<>();
        for (JsonNode item : root.path("data")) {
            if (!item.isObject() || !item.path("id").isTextual()) {
                throw invalidResponse("model discovery");
            }
            String model = item.path("id").asText().trim();
            if (model.startsWith("models/")) {
                model = model.substring("models/".length());
            }
            if (!validModel(model) || model.equals(credential)) {
                throw invalidResponse("model discovery");
            }
            if (!unavailable(item) && supportsText(item, model)) {
                models.add(model);
            }
        }
        return new LlmModelDiscoveryService.DiscoveryResult(List.copyOf(models), 0);
    }

    public boolean validate(String model, String credential) {
        return validate(model, credential, null);
    }

    public boolean validate(String model, String credential, String baseUrl) {
        requireCredential(credential);
        if (!validModel(model)) {
            throw new LlmModelDiscoveryException(400, "A valid xAI model ID is required.");
        }
        ChatRequest body = new ChatRequest(model, List.of(new ChatMessage("user", "ping")), 1);
        JsonNode root = send(endpoint(baseUrl, "/chat/completions", responsesUrl), credential, body,
                validationTimeout, "validation");
        if (!root.isObject() || !root.path("choices").isArray() || root.path("choices").isEmpty()
                || !root.path("choices").get(0).path("message").isObject()) {
            throw invalidResponse("validation");
        }
        return true;
    }

    static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return DEFAULT_BASE_URL;
        }
        try {
            URI uri = URI.create(baseUrl.trim());
            if (!uri.isAbsolute() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawFragment() != null || uri.getRawQuery() != null
                    || !List.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException();
            }
            if (List.of("generativelanguage.googleapis.com", "api.openai.com")
                    .contains(uri.getHost().toLowerCase(Locale.ROOT))) {
                return DEFAULT_BASE_URL;
            }
            String normalized = baseUrl.trim().replaceAll("/+$", "");
            while (normalized.endsWith("/v1/v1")) {
                normalized = normalized.substring(0, normalized.length() - 3);
            }
            return normalized.endsWith("/v1") ? normalized : normalized + "/v1";
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid xAI service configuration.");
        }
    }

    private String endpoint(String requestedBaseUrl, String path, Optional<String> legacyUrl) {
        if (requestedBaseUrl != null) {
            return normalizeBaseUrl(requestedBaseUrl) + path;
        }
        if (configuredBaseUrl.isPresent()) {
            return normalizeBaseUrl(configuredBaseUrl.get()) + path;
        }
        if (legacyUrl.isPresent()) {
            String url = legacyUrl.get();
            URI uri;
            try {
                uri = URI.create(url);
            } catch (IllegalArgumentException exception) {
                throw new LlmModelDiscoveryException(400, "Invalid xAI service configuration.");
            }
            if (uri.getHost() != null && List.of("generativelanguage.googleapis.com", "api.openai.com")
                    .contains(uri.getHost().toLowerCase(Locale.ROOT))) {
                return DEFAULT_BASE_URL + path;
            }
            if ("/chat/completions".equals(path) && url.endsWith("/responses")) {
                return url.substring(0, url.length() - "/responses".length()) + path;
            }
            return url;
        }
        return DEFAULT_BASE_URL + path;
    }

    private static boolean unavailable(JsonNode item) {
        for (String field : List.of("deprecated", "is_deprecated", "decommissioned", "discontinued", "retired", "legacy")) {
            if (item.path(field).asBoolean(false)) {
                return true;
            }
        }
        for (String field : List.of("available", "is_available", "active", "enabled")) {
            if (item.path(field).isBoolean() && !item.path(field).booleanValue()) {
                return true;
            }
        }
        String status = item.path("status").asText("").trim().toLowerCase(Locale.ROOT);
        return List.of("deprecated", "decommissioned", "retired", "legacy", "unavailable", "disabled",
                "inactive", "discontinued").contains(status);
    }

    private static boolean supportsText(JsonNode item, String model) {
        JsonNode outputs = item.path("output_modalities");
        if (outputs.isArray() && !outputs.isEmpty()) {
            boolean allNonText = true;
            for (JsonNode output : outputs) {
                if ("text".equalsIgnoreCase(output.asText()) || "json".equalsIgnoreCase(output.asText())) {
                    return true;
                }
                if (!List.of("image", "video", "audio", "embedding", "vision")
                        .contains(output.asText().toLowerCase(Locale.ROOT))) {
                    allNonText = false;
                }
            }
            if (allNonText) {
                return false;
            }
        }
        String lower = model.toLowerCase(Locale.ROOT);
        return !lower.matches(".*(?:^|[-_.])(?:embeddings?|image|video|audio|tts|whisper|vision-only)"
                + "(?:$|[-_.]).*");
    }

    private JsonNode send(String url, String credential, ChatRequest body, Duration timeout, String operation) {
        long start = System.nanoTime();
        try {
            URI uri = URI.create(url);
            if (!uri.isAbsolute() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawFragment() != null || uri.getRawQuery() != null
                    || !List.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException();
            }
            if (!REQUEST_SLOTS.tryAcquire(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
                throw new LlmModelDiscoveryException(504, "xAI " + operation + " timed out waiting for capacity.");
            }
            HttpResponse<String> response;
            try {
                long remaining = timeout.toNanos() - (System.nanoTime() - start);
                if (remaining <= 0) {
                    throw new LlmModelDiscoveryException(504, "xAI " + operation + " timed out.");
                }
                HttpRequest.Builder builder = HttpRequest.newBuilder().uri(uri)
                        .timeout(Duration.ofNanos(remaining))
                        .header("Authorization", "Bearer " + credential);
                HttpRequest request = body == null ? builder.GET().build()
                        : builder.header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build();
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            } finally {
                REQUEST_SLOTS.release();
            }
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw providerFailure(status, operation, response.body(), credential);
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null) {
                throw invalidResponse(operation);
            }
            return root;
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid xAI credential or service configuration.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "xAI " + operation + " was interrupted.");
        } catch (HttpTimeoutException exception) {
            throw new LlmModelDiscoveryException(504, "xAI " + operation + " timed out.");
        } catch (JsonProcessingException exception) {
            throw invalidResponse(operation);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(503, "xAI " + operation + " service is unavailable.");
        }
    }

    private LlmModelDiscoveryException providerFailure(int status, String operation, String body, String credential) {
        String category = switch (status) {
            case 400 -> "invalid payload or model";
            case 401, 403 -> "API key or permission rejected";
            case 404 -> "model or endpoint not found";
            case 408, 504 -> "request timed out";
            case 429 -> "quota or rate limit reached";
            default -> status >= 500 ? "service unavailable" : "request rejected";
        };
        int responseStatus = status == 429 ? 429 : status == 408 || status == 504 ? 504
                : status >= 500 ? 503 : 502;
        String detail = "";
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode message = root == null ? null : root.path("error").path("message");
            if (message != null && message.isTextual()) {
                String safe = message.asText().replace(credential, "[REDACTED]")
                        .replace(URLEncoder.encode(credential, StandardCharsets.UTF_8), "[REDACTED]")
                        .replaceAll("(?i)bearer\\s+\\S+", "Bearer [REDACTED]")
                        .replaceAll("(?i)(api[_ -]?key|authorization|token|password|secret)\\s*[:=]\\s*\\S+",
                                "$1=[REDACTED]")
                        .replaceAll("(?i)\\b(?:sk|xai)-[a-z0-9_-]+", "[REDACTED]")
                        .replaceAll("[\\p{Cntrl}]", " ");
                detail = " " + safe.substring(0, Math.min(safe.length(), 500));
            } else if (root != null && root.path("error").isTextual()
                    && root.path("error").asText().startsWith("Incorrect API key provided.")) {
                category = "The xAI API key was rejected";
            }
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            // The status remains useful when the provider error body is not JSON.
        }
        return new LlmModelDiscoveryException(responseStatus, status,
                "LLM provider xai returned HTTP " + status + " during " + operation + ": " + category + "." + detail);
    }

    private static void requireCredential(String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "An xAI credential is required.");
        }
    }

    private static boolean validModel(String model) {
        return model != null && !model.isBlank() && model.length() <= 512
                && !model.contains("..") && model.equals(model.trim())
                && model.chars().noneMatch(Character::isISOControl);
    }

    private static LlmModelDiscoveryException invalidResponse(String operation) {
        return new LlmModelDiscoveryException(502, "xAI " + operation + " returned an invalid response.");
    }
}
