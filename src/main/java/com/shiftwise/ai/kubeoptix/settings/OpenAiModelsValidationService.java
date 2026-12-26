package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

@ApplicationScoped
public class OpenAiModelsValidationService {
    private static final String DEFAULT_BASE_URL = "https://api.openai.com/v1";
    static final int MAX_MODELS = 20;
    static final int MAX_CONCURRENT_REQUESTS = 4;
    static final Semaphore REQUEST_SLOTS = new Semaphore(MAX_CONCURRENT_REQUESTS);

    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.openai.chat-completions-url",
            defaultValue = "https://api.openai.com/v1/chat/completions")
    String chatCompletionsUrl;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    Duration requestTimeout = Duration.ofSeconds(15);
    Duration operationTimeout = Duration.ofSeconds(15);

    LlmModelDiscoveryService.DiscoveryResult discover(String url, String credential) {
        requireCredential(credential);
        long deadline = System.nanoTime() + operationTimeout.toNanos();
        Set<String> models = new LinkedHashSet<>();
        Set<String> cursors = new LinkedHashSet<>();
        String pageUrl = url;
        while (true) {
            JsonNode root = send(pageUrl, credential, null, deadline, "model discovery");
            if (!root.isObject() || !root.path("data").isArray()
                    || root.has("has_more") && !root.path("has_more").isBoolean()) {
                throw invalidResponse("model discovery");
            }
            String lastId = null;
            for (JsonNode item : root.path("data")) {
                if (!item.isObject() || !item.path("id").isTextual()) {
                    throw invalidResponse("model discovery");
                }
                lastId = item.path("id").textValue();
                String model = lastId.trim();
                if (model.startsWith("models/")) {
                    model = model.substring("models/".length());
                }
                if (!validModel(model) || model.contains(credential)) {
                    throw invalidResponse("model discovery");
                }
                String lower = model.toLowerCase(Locale.ROOT);
                if (!List.of("embedding", "moderation", "dall-e", "image", "whisper", "tts", "audio",
                        "transcribe", "realtime", "video", "sora").stream().anyMatch(lower::contains)
                        && !unavailable(item)) {
                    models.add(model);
                }
            }
            if (!root.path("has_more").asBoolean(false)) {
                return new LlmModelDiscoveryService.DiscoveryResult(List.copyOf(models), 0);
            }
            String cursor = root.path("last_id").isTextual() ? root.path("last_id").textValue() : lastId;
            if (cursor == null || !validModel(cursor) || !cursors.add(cursor)) {
                throw invalidResponse("model discovery");
            }
            pageUrl = url + "?after=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
        }
    }

    static String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return DEFAULT_BASE_URL;
        }
        URI uri = serviceUri(baseUrl.trim());
        if (otherProvider(uri)) {
            return DEFAULT_BASE_URL;
        }
        String normalized = baseUrl.trim().replaceAll("/+$", "");
        while (normalized.endsWith("/v1/v1")) {
            normalized = normalized.substring(0, normalized.length() - 3);
        }
        return normalized.endsWith("/v1") ? normalized : normalized + "/v1";
    }

    static String endpoint(String requestedBaseUrl, String configuredUrl, String path) {
        if (requestedBaseUrl != null) {
            return normalizeBaseUrl(requestedBaseUrl) + path;
        }
        if (configuredUrl == null || configuredUrl.isBlank()) {
            return DEFAULT_BASE_URL + path;
        }
        URI uri = serviceUri(configuredUrl);
        return otherProvider(uri) ? DEFAULT_BASE_URL + path
                : configuredUrl.replaceAll("(?:/v1){2,}(?=/|$)", "/v1");
    }

    private static URI serviceUri(String url) {
        try {
            URI uri = URI.create(url);
            if (!uri.isAbsolute() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !List.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException();
            }
            return uri;
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid OpenAI service configuration.");
        }
    }

    private static boolean otherProvider(URI uri) {
        return List.of("generativelanguage.googleapis.com", "api.x.ai")
                .contains(uri.getHost().toLowerCase(Locale.ROOT));
    }

    private static boolean unavailable(JsonNode item) {
        for (String field : List.of("deprecated", "isDeprecated", "is_deprecated", "discontinued",
                "decommissioned", "retired", "legacy")) {
            if (item.path(field).asBoolean(false)) {
                return true;
            }
        }
        for (String field : List.of("available", "isAvailable", "is_available", "active", "enabled")) {
            if (item.path(field).isBoolean() && !item.path(field).booleanValue()) {
                return true;
            }
        }
        for (String field : List.of("status", "state", "availability", "lifecycle")) {
            String value = item.path(field).asText("").toLowerCase(Locale.ROOT).replace('_', ' ');
            if (value.matches(".*\\b(deprecated|discontinued|legacy|unavailable|retired|decommissioned|disabled|inactive)\\b.*")
                    || value.contains("no longer available")) {
                return true;
            }
        }
        String description = item.path("description").asText("").toLowerCase(Locale.ROOT);
        return description.matches("(?s).*\\b(?:this |the )?(?:model|version) (?:is |has been )"
                + "(?:deprecated|discontinued|unavailable|retired|decommissioned|no longer available)\\b.*");
    }

    public OpenAiModelsValidationResponse validate(List<String> models, String credential) {
        return validate(models, credential, null);
    }

    public OpenAiModelsValidationResponse validate(List<String> models, String credential, String baseUrl) {
        requireCredential(credential);
        if (models == null || models.isEmpty() || models.size() > MAX_MODELS
                || models.stream().anyMatch(model -> !validModel(model))
                || models.stream().distinct().count() != models.size()) {
            throw new LlmModelDiscoveryException(400, "Provide between 1 and 20 unique valid model IDs.");
        }

        long deadline = System.nanoTime() + operationTimeout.toNanos();
        ExecutorService executor = Executors.newFixedThreadPool(Math.min(MAX_CONCURRENT_REQUESTS, models.size()));
        CompletionService<Integer> completed = new ExecutorCompletionService<>(executor);
        List<Future<Integer>> futures = new ArrayList<>();
        boolean[] available = new boolean[models.size()];
        try {
            for (int i = 0; i < models.size(); i++) {
                int index = i;
                futures.add(completed.submit(() -> validateModel(models.get(index), credential, baseUrl, deadline)
                        ? index : -1));
            }
            int inconclusive = 0;
            for (int i = 0; i < models.size(); i++) {
                long remaining = deadline - System.nanoTime();
                Future<Integer> result = remaining > 0 ? completed.poll(remaining, TimeUnit.NANOSECONDS) : null;
                if (result == null) {
                    throw new LlmModelDiscoveryException(504, "OpenAI validation timed out.");
                }
                int index = result.get();
                if (index < 0) {
                    inconclusive++;
                } else {
                    available[index] = true;
                }
            }
            List<String> confirmed = new ArrayList<>();
            for (int i = 0; i < models.size(); i++) {
                if (available[i]) {
                    confirmed.add(models.get(i));
                }
            }
            return new OpenAiModelsValidationResponse(confirmed, models.size(), inconclusive);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "OpenAI validation was interrupted.");
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof LlmModelDiscoveryException failure) {
                throw failure;
            }
            throw new LlmModelDiscoveryException(502, "OpenAI validation failed.");
        } finally {
            futures.forEach(future -> future.cancel(true));
            executor.shutdownNow();
        }
    }

    private boolean validateModel(String model, String credential, String baseUrl, long deadline) {
        Map<String, Object> body = Map.of(
                "model", model,
                "messages", List.of(Map.of("role", "user", "content", "ping")),
                "max_tokens", 32);
        JsonNode root = send(endpoint(baseUrl, chatCompletionsUrl, "/chat/completions"),
                credential, body, deadline, "validation");
        JsonNode choices = root.path("choices");
        if (!root.isObject() || !choices.isArray() || choices.isEmpty()) {
            throw invalidResponse("validation");
        }
        for (JsonNode choice : choices) {
            JsonNode message = choice.path("message");
            if (!message.isObject() || !message.has("content") && !message.has("tool_calls")
                    && !message.has("refusal")
                    || message.has("tool_calls") && !message.path("tool_calls").isArray()) {
                throw invalidResponse("validation");
            }
            return true;
        }
        return false;
    }

    private JsonNode send(String url, String credential, Map<String, Object> body, long deadline, String operation) {
        try {
            URI uri = URI.create(url);
            if (!uri.isAbsolute() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawFragment() != null
                    || !List.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException();
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0 || !REQUEST_SLOTS.tryAcquire(remaining, TimeUnit.NANOSECONDS)) {
                throw new LlmModelDiscoveryException(504, "OpenAI " + operation + " timed out waiting for capacity.");
            }
            HttpResponse<String> response;
            try {
                remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw new LlmModelDiscoveryException(504, "OpenAI " + operation + " timed out.");
                }
                HttpRequest.Builder builder = HttpRequest.newBuilder().uri(uri)
                        .timeout(Duration.ofNanos(Math.min(remaining, requestTimeout.toNanos())))
                        .header("Authorization", "Bearer " + credential);
                HttpRequest request = body == null ? builder.GET().build()
                        : builder.header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build();
                response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            } finally {
                REQUEST_SLOTS.release();
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                if (body != null && body.containsKey("max_tokens") && response.statusCode() == 400
                        && body.get("model").toString().toLowerCase(Locale.ROOT).matches("^(o1|o3|o4|gpt-5).*")
                        && requiresCompletionTokens(response.body())) {
                    Map<String, Object> retry = Map.of("model", body.get("model"), "messages", body.get("messages"),
                            "max_completion_tokens", 32);
                    return send(url, credential, retry, deadline, operation);
                }
                throw providerFailure(response.statusCode(), operation, response.body(), credential);
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null || root.isNull()) {
                throw invalidResponse(operation);
            }
            return root;
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid OpenAI credential or service configuration.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "OpenAI " + operation + " was interrupted.");
        } catch (HttpTimeoutException exception) {
            throw new LlmModelDiscoveryException(504, "OpenAI " + operation + " timed out.");
        } catch (JsonProcessingException exception) {
            throw invalidResponse(operation);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(503, "OpenAI " + operation + " service is unavailable.");
        }
    }

    private boolean requiresCompletionTokens(String body) {
        String message = rawProviderMessage(body).toLowerCase(Locale.ROOT);
        return message.contains("max_tokens") && message.contains("max_completion_tokens")
                && (message.contains("unsupported") || message.contains("not supported")
                        || message.contains("not support"));
    }

    private LlmModelDiscoveryException providerFailure(int status, String operation, String body, String credential) {
        String category = switch (status) {
            case 400 -> "invalid payload or model";
            case 401, 403 -> "credential or permission rejected";
            case 404 -> "model or endpoint not found";
            case 408, 504 -> "request timed out";
            case 429 -> "quota or rate limit reached";
            default -> status >= 500 ? "service unavailable" : "request rejected";
        };
        int responseStatus = status == 429 ? 429 : status == 408 || status == 504 ? 504
                : status >= 500 ? 503 : 502;
        String detail = rawProviderMessage(body).replace(credential, "[REDACTED]")
                .replaceAll("(?i)" + Pattern.quote(URLEncoder.encode(credential, StandardCharsets.UTF_8)), "[REDACTED]")
                .replaceAll("(?i)\\bbearer\\s+[^\\s&,;]+", "Bearer [REDACTED]")
                .replaceAll("(?i)(api[_ -]?key|authorization|key)(\\s*[:=]\\s*|\\s+)[^\\s&,;]+", "$1$2[REDACTED]")
                .replaceAll("(?i)\\bsk-[a-z0-9_-]+", "[REDACTED]")
                .replaceAll("[\\p{Cntrl}]+", " ");
        if (detail.length() > 500) {
            detail = detail.substring(0, 500);
        }
        return new LlmModelDiscoveryException(responseStatus, status,
                "OpenAI " + operation + " failed: " + category + " (HTTP " + status + ")."
                        + (detail.isBlank() ? "" : " " + detail));
    }

    private String rawProviderMessage(String body) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode message = root == null ? null : root.path("error").path("message");
            return message != null && message.isTextual() ? message.textValue() : "";
        } catch (JsonProcessingException exception) {
            return "";
        }
    }

    private static LlmModelDiscoveryException invalidResponse(String operation) {
        return new LlmModelDiscoveryException(502, "OpenAI returned an invalid " + operation + " response.");
    }

    private static void requireCredential(String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "An OpenAI credential is required.");
        }
    }

    private static boolean validModel(String model) {
        return model != null && model.length() <= 160 && model.matches("[A-Za-z0-9._:/-]+");
    }
}
