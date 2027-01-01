package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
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
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@ApplicationScoped
public class AnthropicModelValidationService {
    static final int MAX_CONCURRENT_REQUESTS = 4;
    static final Semaphore REQUEST_SLOTS = new Semaphore(MAX_CONCURRENT_REQUESTS);

    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.anthropic.messages-url",
            defaultValue = "https://api.anthropic.com/v1/messages")
    String messagesUrl;

    @ConfigProperty(name = "kubeoptix.llm.anthropic.models-url",
            defaultValue = "https://api.anthropic.com/v1/models")
    String modelsUrl;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
    Duration discoveryTimeout = Duration.ofSeconds(20);
    Duration validationTimeout = Duration.ofSeconds(15);

    public LlmModelDiscoveryService.DiscoveryResult discover(String credential) {
        requireCredential(credential);
        long start = System.nanoTime();
        Set<String> models = new LinkedHashSet<>();
        Set<String> cursors = new LinkedHashSet<>();
        String cursor = null;
        while (true) {
            long remaining = discoveryTimeout.toNanos() - (System.nanoTime() - start);
            if (remaining <= 0) {
                throw new LlmModelDiscoveryException(504, "Anthropic model discovery timed out.");
            }
            String url = modelsUrl + (modelsUrl.contains("?") ? "&" : "?") + "limit=100";
            if (cursor != null) {
                url += "&after_id=" + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
            }
            JsonNode root = send(url, credential, null, Duration.ofNanos(remaining), "model discovery");
            if (!root.isObject() || !root.path("data").isArray() || !root.path("has_more").isBoolean()) {
                throw invalidResponse("model discovery");
            }
            for (JsonNode item : root.path("data")) {
                if (!item.isObject() || !item.path("id").isTextual()) {
                    throw invalidResponse("model discovery");
                }
                String model = item.path("id").textValue();
                if (!validModel(model) || model.contains(credential)) {
                    throw invalidResponse("model discovery");
                }
                models.add(model);
            }
            if (!root.path("has_more").booleanValue()) {
                return new LlmModelDiscoveryService.DiscoveryResult(List.copyOf(models), 0);
            }
            JsonNode lastId = root.path("last_id");
            if (!lastId.isTextual() || !validModel(lastId.textValue())
                    || root.path("data").isEmpty()
                    || !lastId.textValue().equals(root.path("data").get(root.path("data").size() - 1).path("id").asText())
                    || !cursors.add(lastId.textValue())) {
                throw invalidResponse("model discovery");
            }
            cursor = lastId.textValue();
        }
    }

    public boolean validate(String model, String credential) {
        requireCredential(credential);
        if (!validModel(model)) {
            throw new LlmModelDiscoveryException(400, "A valid Anthropic model ID is required.");
        }

        Map<String, Object> tool = Map.of(
                "name", "availability_probe",
                "description", "Confirm that tool calling works.",
                "input_schema", Map.of(
                        "type", "object",
                        "properties", Map.of("status", Map.of("type", "string")),
                        "required", List.of("status")));
        Map<String, Object> body = Map.of(
                "model", model,
                "max_tokens", 1024,
                "messages", List.of(Map.of("role", "user", "content", "Call availability_probe with status ok.")),
                "tools", List.of(tool),
                "tool_choice", Map.of("type", "tool", "name", "availability_probe"));

        JsonNode root = send(messagesUrl, credential, body, validationTimeout, "validation");
        if (!root.isObject() || !root.path("stop_reason").isTextual() || !root.path("content").isArray()) {
            throw invalidResponse("validation");
        }
        for (JsonNode part : root.path("content")) {
            if (!part.isObject() || !part.path("type").isTextual()) {
                throw invalidResponse("validation");
            }
            if ("tool_use".equals(part.path("type").asText())
                    && (!part.path("name").isTextual() || !part.path("input").isObject())) {
                throw invalidResponse("validation");
            }
            if ("tool_use".equals(root.path("stop_reason").asText())
                    && "tool_use".equals(part.path("type").asText())
                    && "availability_probe".equals(part.path("name").asText())) {
                return true;
            }
        }
        return false;
    }

    private JsonNode send(String url, String credential, Map<String, Object> body, Duration timeout, String operation) {
        long start = System.nanoTime();
        try {
            URI uri = URI.create(url);
            if (!uri.isAbsolute() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawFragment() != null
                    || !List.of("http", "https").contains(uri.getScheme().toLowerCase(Locale.ROOT))) {
                throw new IllegalArgumentException();
            }
            if (!REQUEST_SLOTS.tryAcquire(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
                throw new LlmModelDiscoveryException(504, "Anthropic " + operation + " timed out waiting for capacity.");
            }
            HttpResponse<String> response;
            try {
                long remaining = timeout.toNanos() - (System.nanoTime() - start);
                if (remaining <= 0) {
                    throw new LlmModelDiscoveryException(504, "Anthropic " + operation + " timed out.");
                }
                HttpRequest.Builder builder = HttpRequest.newBuilder().uri(uri)
                        .timeout(Duration.ofNanos(remaining))
                        .header("x-api-key", credential)
                        .header("anthropic-version", "2023-06-01");
                HttpRequest request = body == null ? builder.GET().build()
                        : builder.header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build();
                CompletableFuture<HttpResponse<String>> pending =
                        httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString());
                try {
                    remaining = timeout.toNanos() - (System.nanoTime() - start);
                    if (remaining <= 0) {
                        throw new TimeoutException();
                    }
                    response = pending.get(remaining, TimeUnit.NANOSECONDS);
                } catch (TimeoutException exception) {
                    pending.cancel(true);
                    throw new LlmModelDiscoveryException(504, "Anthropic " + operation + " timed out.");
                } catch (InterruptedException exception) {
                    pending.cancel(true);
                    throw exception;
                } catch (ExecutionException exception) {
                    if (exception.getCause() instanceof HttpTimeoutException) {
                        throw new LlmModelDiscoveryException(504, "Anthropic " + operation + " timed out.");
                    }
                    throw new LlmModelDiscoveryException(503, "Anthropic " + operation + " service is unavailable.");
                }
            } finally {
                REQUEST_SLOTS.release();
            }
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                int mapped = status == 429 ? 429 : status == 408 ? 504 : status >= 500 ? 503 : 502;
                String detail = switch (status) {
                    case 401, 403 -> "credential rejected or permission denied";
                    case 429 -> "rate limit reached";
                    case 529 -> "service overloaded";
                    default -> status >= 500 ? "service unavailable" : "request rejected";
                };
                throw new LlmModelDiscoveryException(mapped, status,
                        "Anthropic " + operation + " failed: " + detail + " (HTTP " + status + ").");
            }
            JsonNode root = objectMapper.readTree(response.body());
            if (root == null) {
                throw invalidResponse(operation);
            }
            return root;
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid Anthropic credential or service configuration.");
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "Anthropic " + operation + " was interrupted.");
        } catch (JsonProcessingException exception) {
            throw invalidResponse(operation);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(503, "Anthropic " + operation + " service is unavailable.");
        }
    }

    private static void requireCredential(String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "An Anthropic credential is required.");
        }
    }

    private static boolean validModel(String model) {
        return model != null && model.length() <= 160 && model.matches("[A-Za-z0-9._-]+");
    }

    private static LlmModelDiscoveryException invalidResponse(String operation) {
        return new LlmModelDiscoveryException(502, "Anthropic returned an invalid " + operation + " response.");
    }
}
