package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;

@ApplicationScoped
class LlmCatalogClient {
    @Inject
    ObjectMapper mapper;

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    JsonNode get(HttpRequest request, LlmProvider provider) {
        return get(request, provider, (status, body) -> providerFailure(provider, status));
    }

    JsonNode get(HttpRequest request, LlmProvider provider,
            BiFunction<Integer, String, LlmModelDiscoveryException> errorFactory) {
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw errorFactory.apply(response.statusCode(), response.body());
            }
            if (response.body() == null || response.body().isBlank()) {
                throw new LlmModelDiscoveryException(502, "LLM provider returned an invalid model response.");
            }
            JsonNode root;
            try {
                root = mapper.readTree(response.body());
            } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
                throw new LlmModelDiscoveryException(502, "LLM provider returned an invalid model response.", exception);
            }
            if (root == null || root.isNull()) {
                throw new LlmModelDiscoveryException(502, "LLM provider returned an invalid model response.");
            }
            return root;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new LlmModelDiscoveryException(502, "LLM provider model discovery was interrupted", exception);
        } catch (IOException exception) {
            throw new LlmModelDiscoveryException(502, "Unable to connect to the LLM provider or parse its response.",
                    exception);
        }
    }

    static LlmModelDiscoveryException providerFailure(LlmProvider provider, int status) {
        return new LlmModelDiscoveryException(502, status,
                "LLM provider " + provider.value() + " returned HTTP " + status + " during model discovery.");
    }

    static HttpRequest.Builder request(String url) {
        try {
            return HttpRequest.newBuilder().uri(URI.create(url)).timeout(Duration.ofSeconds(20)).GET();
        } catch (IllegalArgumentException exception) {
            throw new LlmModelDiscoveryException(400, "Invalid provider credential or service configuration.");
        }
    }

    static String pageUrl(String url, String name, String token) {
        if (token == null) {
            return url;
        }
        return url + (url.contains("?") ? "&" : "?") + name + "="
                + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    static List<String> ids(JsonNode root, String field) {
        JsonNode array = root.isArray() ? root : root.get(field);
        if (array == null || !array.isArray()) {
            throw new LlmModelDiscoveryException(502, "LLM provider returned an invalid model response.");
        }
        Set<String> result = new LinkedHashSet<>();
        for (JsonNode item : array) {
            JsonNode id = item.isTextual() ? item : item.get("id");
            if (id == null || !id.isTextual() || id.asText().isBlank()) {
                throw new LlmModelDiscoveryException(502, "LLM provider returned an invalid model response.");
            }
            result.add(id.asText().trim());
        }
        return List.copyOf(result);
    }
}
