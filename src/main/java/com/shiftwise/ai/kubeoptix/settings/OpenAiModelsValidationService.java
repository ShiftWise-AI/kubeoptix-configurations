package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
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

@ApplicationScoped
public class OpenAiModelsValidationService {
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
    Duration requestTimeout = Duration.ofSeconds(10);
    Duration operationTimeout = Duration.ofSeconds(15);

    LlmModelDiscoveryService.DiscoveryResult discover(String url, String credential) {
        requireCredential(credential);
        JsonNode root = send(url, credential, null, System.nanoTime() + operationTimeout.toNanos(), "model discovery");
        if (!root.isObject() || !root.path("data").isArray()) {
            throw invalidResponse("model discovery");
        }
        Set<String> models = new LinkedHashSet<>();
        for (JsonNode item : root.path("data")) {
            if (!item.isObject() || !item.path("id").isTextual()) {
                throw invalidResponse("model discovery");
            }
            String model = item.path("id").textValue();
            if (!validModel(model) || model.contains(credential)) {
                throw invalidResponse("model discovery");
            }
            String lower = model.toLowerCase(Locale.ROOT);
            if (!List.of("embedding", "moderation", "dall-e", "image", "whisper", "tts", "audio",
                    "transcribe", "realtime", "davinci", "babbage").stream().anyMatch(lower::contains)) {
                models.add(model);
            }
        }
        return new LlmModelDiscoveryService.DiscoveryResult(List.copyOf(models), 0);
    }

    public OpenAiModelsValidationResponse validate(List<String> models, String credential) {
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
                futures.add(completed.submit(() -> validateModel(models.get(index), credential, deadline) ? index : -1));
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

    private boolean validateModel(String model, String credential, long deadline) {
        Map<String, Object> function = Map.of(
                "name", "availability_probe",
                "description", "Confirm that function calling works.",
                "parameters", Map.of("type", "object", "properties", Map.of()));
        Map<String, Object> body = Map.of(
                "model", model,
                "messages", List.of(Map.of("role", "user", "content", "Call the availability_probe function.")),
                "tools", List.of(Map.of("type", "function", "function", function)),
                "tool_choice", Map.of("type", "function", "function", Map.of("name", "availability_probe")),
                "max_completion_tokens", 128);
        JsonNode root = send(chatCompletionsUrl, credential, body, deadline, "validation");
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
            for (JsonNode call : message.path("tool_calls")) {
                if (!call.isObject() || !call.path("function").isObject()
                        || !call.path("function").path("name").isTextual()) {
                    throw invalidResponse("validation");
                }
                if ("availability_probe".equals(call.path("function").path("name").textValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private JsonNode send(String url, String credential, Map<String, Object> body, long deadline, String operation) {
        try {
            URI uri = URI.create(url);
            if (!uri.isAbsolute() || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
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
                throw providerFailure(response.statusCode(), operation);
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

    private static LlmModelDiscoveryException providerFailure(int status, String operation) {
        String category = switch (status) {
            case 401, 403 -> "credential or permission rejected";
            case 404 -> "model or endpoint not found";
            case 408, 504 -> "request timed out";
            case 429 -> "quota or rate limit reached";
            default -> status >= 500 ? "service unavailable" : "request rejected";
        };
        int responseStatus = status == 429 ? 429 : status == 408 || status == 504 ? 504
                : status >= 500 ? 503 : 502;
        return new LlmModelDiscoveryException(responseStatus, status,
                "OpenAI " + operation + " failed: " + category + " (HTTP " + status + ").");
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
