package com.shiftwise.ai.kubeoptix.settings;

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
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@ApplicationScoped
public class OpenAiModelsValidationService {
    static final int MAX_MODELS = 20;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.openai.chat-completions-url",
            defaultValue = "https://api.openai.com/v1/chat/completions")
    String chatCompletionsUrl;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public OpenAiModelsValidationResponse validate(List<String> models, String credential) {
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "An OpenAI credential is required.");
        }
        if (models == null || models.isEmpty() || models.size() > MAX_MODELS
                || models.stream().anyMatch(model -> model == null || model.length() > 160
                || !model.matches("[A-Za-z0-9._:/-]+"))
                || models.stream().distinct().count() != models.size()) {
            throw new LlmModelDiscoveryException(400, "Provide between 1 and 20 unique valid model IDs.");
        }

        boolean[] confirmed = new boolean[models.size()];
        int inconclusive = 0;
        ExecutorService executor = Executors.newFixedThreadPool(4);
        CompletionService<ModelResult> completions = new ExecutorCompletionService<>(executor);
        List<Future<ModelResult>> pending = new ArrayList<>();
        int next = 0;
        try {
            while (next < models.size() && next < 4) {
                int index = next++;
                pending.add(completions.submit(() -> new ModelResult(index, validateModel(models.get(index), credential))));
            }
            int completed = 0;
            while (completed < models.size()) {
                try {
                    Future<ModelResult> future = completions.take();
                    pending.remove(future);
                    ModelResult result = future.get();
                    if (result.confirmed()) {
                        confirmed[result.index()] = true;
                    } else {
                        inconclusive++;
                    }
                } catch (ExecutionException exception) {
                    if (exception.getCause() instanceof LlmModelDiscoveryException discoveryException) {
                        throw discoveryException;
                    }
                    if (exception.getCause() instanceof IOException) {
                        inconclusive++;
                    } else {
                        throw new LlmModelDiscoveryException(502, "OpenAI model validation failed.",
                                exception.getCause());
                    }
                }
                completed++;
                if (next < models.size()) {
                    int index = next++;
                    pending.add(completions.submit(() -> new ModelResult(index,
                            validateModel(models.get(index), credential))));
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "OpenAI model validation was interrupted.", exception);
        } finally {
            pending.forEach(future -> future.cancel(true));
            executor.shutdownNow();
        }
        List<String> available = new ArrayList<>();
        for (int index = 0; index < models.size(); index++) {
            if (confirmed[index]) {
                available.add(models.get(index));
            }
        }
        return new OpenAiModelsValidationResponse(available, models.size(), inconclusive);
    }

    private record ModelResult(int index, boolean confirmed) {}

    private boolean validateModel(String model, String credential) throws IOException, InterruptedException {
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
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(chatCompletionsUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + credential)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new LlmModelDiscoveryException(502, response.statusCode(),
                    "OpenAI rejected the credential or account permissions (HTTP " + response.statusCode() + ").");
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return false;
        }
        JsonNode root = objectMapper.readTree(response.body());
        if (root == null) {
            return false;
        }
        JsonNode choices = root.path("choices");
        if (!choices.isArray()) {
            return false;
        }
        for (JsonNode choice : choices) {
            JsonNode calls = choice.path("message").path("tool_calls");
            if (calls.isArray()) {
                for (JsonNode call : calls) {
                    if ("availability_probe".equals(call.path("function").path("name").asText())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}
