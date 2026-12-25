package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;

@ApplicationScoped
public class LlmModelDiscoveryService {

    private static final Logger LOG = Logger.getLogger(LlmModelDiscoveryService.class);
    private static final long VERIFICATION_BUDGET_NANOS = Duration.ofSeconds(90).toNanos();

    @Inject
    ObjectMapper objectMapper;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.openai.models-url", defaultValue = "https://api.openai.com/v1/models")
    String openAiModelsUrl;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.gemini.models-url",
            defaultValue = "https://generativelanguage.googleapis.com/v1beta/models")
    String geminiModelsUrl;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.anthropic.models-url", defaultValue = "https://api.anthropic.com/v1/models")
    String anthropicModelsUrl;

    @Inject
    @ConfigProperty(name = "kubeoptix.llm.xai.models-url", defaultValue = "https://api.x.ai/v1/models")
    String xAiModelsUrl;

    @Inject
    OpenAiModelsValidationService openAiModelsValidationService;

    @Inject
    GeminiModelValidationService geminiModelValidationService;

    @Inject
    AnthropicModelValidationService anthropicModelValidationService;

    @Inject
    XAiModelValidationService xAiModelValidationService;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    LongSupplier nanoTime = System::nanoTime;

    public record DiscoveryResult(List<String> models, int inconclusive) {}

    public DiscoveryResult discover(LlmProvider provider, String credential) {
        if (provider == null) {
            throw new LlmModelDiscoveryException(400, "provider must be provided");
        }
        if (provider == LlmProvider.LEGACY) {
            throw new LlmModelDiscoveryException(400, "Unknown LLM provider");
        }
        if (credential == null || credential.isBlank()) {
            throw new LlmModelDiscoveryException(400, "credential must be provided or configured");
        }

        HttpRequest request;
        try {
            request = switch (provider) {
                case OPENAI -> bearerRequest(openAiModelsUrl, credential);
                case GEMINI -> HttpRequest.newBuilder()
                        .uri(URI.create(geminiModelsUrl + separator(geminiModelsUrl)
                                + "key=" + URLEncoder.encode(credential, StandardCharsets.UTF_8)))
                        .timeout(Duration.ofSeconds(20))
                        .GET()
                        .build();
                case ANTHROPIC -> HttpRequest.newBuilder()
                        .uri(URI.create(anthropicModelsUrl))
                        .timeout(Duration.ofSeconds(20))
                        .header("x-api-key", credential)
                        .header("anthropic-version", "2023-06-01")
                        .GET()
                        .build();
                case XAI -> bearerRequest(xAiModelsUrl, credential);
                case AZURE_OPENAI -> throw new LlmModelDiscoveryException(400,
                        "Azure OpenAI model discovery is unavailable; configure the deployment name manually.");
                case CURSOR -> throw new LlmModelDiscoveryException(400,
                        "Cursor model discovery is unavailable; configure the Cursor model manually. "
                                + "The existing Cursor integration is not assumed to be an OpenAI-compatible API.");
                case LEGACY -> throw new LlmModelDiscoveryException(400, "Unknown LLM provider");
            };
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid provider credential or service configuration");
        }

        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new LlmModelDiscoveryException(502, response.statusCode(), providerError(provider, response));
            }
            if (response.body() == null || response.body().isBlank()) {
                return new DiscoveryResult(List.of(), 0);
            }
            try {
                return verifyModels(provider, parseModels(response.body(), provider), credential);
            } catch (IOException exception) {
                throw new LlmModelDiscoveryException(502, "LLM provider returned an invalid model response.",
                        exception);
            }
        } catch (LlmModelDiscoveryException exception) {
            throw exception;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "LLM provider model discovery was interrupted", exception);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(502, "Unable to connect to the LLM provider.", exception);
        }
    }

    private String providerError(LlmProvider provider, HttpResponse<String> response) {
        String message = "LLM provider " + provider.value() + " returned HTTP " + response.statusCode()
                + " during model discovery.";
        if (provider == LlmProvider.XAI && response.statusCode() == 400 && response.body() != null) {
            try {
                JsonNode error = objectMapper.readTree(response.body());
                if (error != null && "Incorrect API key provided. You can obtain an API key from https://console.x.ai."
                        .equals(error.path("error").asText())) {
                    return message + " The xAI API key was rejected; check or replace it in the xAI console.";
                }
            } catch (IOException exception) {
                return message;
            }
        }
        return message;
    }

    private HttpRequest bearerRequest(String url, String credential) {
        return HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + credential)
                .GET()
                .build();
    }

    private String separator(String url) {
        return url.contains("?") ? "&" : "?";
    }

    List<String> parseModels(String body, LlmProvider provider) throws IOException {
        JsonNode root = objectMapper.readTree(body);
        if (root == null || root.isNull()) {
            throw new IOException("Invalid model response");
        }

        Set<String> models = new LinkedHashSet<>();
        JsonNode array = root.isArray() ? root
                : root.has("data") ? root.get("data")
                : root.has("models") ? root.get("models")
                : null;
        if (array == null || !array.isArray()) {
            throw new IOException("Invalid model response");
        }

        for (JsonNode item : array) {
            String model;
            if (item.isTextual()) {
                model = item.asText();
            } else if (provider == LlmProvider.GEMINI && item.has("name")) {
                model = item.get("name").asText();
                if (model.startsWith("models/")) {
                    model = model.substring("models/".length());
                }
            } else if (item.has("id")) {
                model = item.get("id").asText();
            } else if (item.has("name")) {
                model = item.get("name").asText();
            } else {
                model = null;
            }
            if (model != null && !model.isBlank()) {
                String normalized = model.trim();
                if (provider != LlmProvider.GEMINI || supportsGeminiAnalyzer(item, normalized)) {
                    models.add(normalized);
                }
            }
        }
        return new ArrayList<>(models);
    }

    private DiscoveryResult verifyModels(LlmProvider provider, List<String> models, String credential) {
        List<String> verified = new ArrayList<>();
        int inconclusive = 0;
        long startTime = nanoTime.getAsLong();
        if (provider == LlmProvider.OPENAI) {
            for (int start = 0; start < models.size(); start += OpenAiModelsValidationService.MAX_MODELS) {
                if (nanoTime.getAsLong() - startTime >= VERIFICATION_BUDGET_NANOS) {
                    inconclusive += models.size() - start;
                    break;
                }
                List<String> batch = models.subList(start,
                        Math.min(start + OpenAiModelsValidationService.MAX_MODELS, models.size()));
                OpenAiModelsValidationResponse result = openAiModelsValidationService.validate(batch, credential);
                verified.addAll(result.models());
                inconclusive += result.inconclusive();
            }
            return new DiscoveryResult(verified, inconclusive);
        }

        for (int index = 0; index < models.size(); index++) {
            if (nanoTime.getAsLong() - startTime >= VERIFICATION_BUDGET_NANOS) {
                inconclusive += models.size() - index;
                break;
            }
            String model = models.get(index);
            try {
                boolean compatible = switch (provider) {
                    case GEMINI -> geminiModelValidationService.validate(model, credential);
                    case ANTHROPIC -> anthropicModelValidationService.validate(model, credential);
                    case XAI -> xAiModelValidationService.validate(model, credential);
                    default -> false;
                };
                if (compatible) {
                    verified.add(model);
                } else {
                    inconclusive++;
                }
            } catch (LlmModelDiscoveryException exception) {
                if (exception.providerStatusCode() == 404) {
                    continue;
                }
                if (exception.providerStatusCode() == 400
                        || exception.providerStatusCode() >= 500 && exception.providerStatusCode() < 600
                        || exception.getCause() instanceof IOException) {
                    if (exception.providerStatusCode() == 0) {
                        LOG.warnf("Model validation inconclusive for provider %s: I/O failure", provider.value());
                    } else {
                        LOG.warnf("Model validation inconclusive for provider %s: provider HTTP %d",
                                provider.value(), exception.providerStatusCode());
                    }
                    inconclusive++;
                    continue;
                }
                throw exception;
            }
        }
        return new DiscoveryResult(verified, inconclusive);
    }

    private boolean supportsGeminiAnalyzer(JsonNode item, String model) {
        String normalized = model.toLowerCase();
        if (List.of("embedding", "aqa", "imagen", "veo", "tts", "audio", "whisper", "robotics")
                .stream().anyMatch(normalized::contains)) {
            return false;
        }

        JsonNode methods = item.path("supportedGenerationMethods");
        if (!methods.isArray()) {
            return false;
        }
        boolean supportsGeneration = false;
        for (JsonNode method : methods) {
            if ("generateContent".equals(method.asText())) {
                supportsGeneration = true;
                break;
            }
        }
        if (!supportsGeneration) {
            return false;
        }

        JsonNode inputTokenLimit = item.get("inputTokenLimit");
        return inputTokenLimit == null || inputTokenLimit.isNumber() && inputTokenLimit.asInt() >= 32768;
    }
}
