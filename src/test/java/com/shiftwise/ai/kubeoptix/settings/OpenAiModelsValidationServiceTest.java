package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiModelsValidationServiceTest {
    @Test
    void confirmsModelsThatRespondToMinimalChatRequests() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            assertEquals("Bearer test-key", exchange.getRequestHeaders().getFirst("Authorization"));
            assertEquals(3, request.size());
            assertEquals(32, request.path("max_tokens").asInt());
            assertEquals("ping", request.path("messages").get(0).path("content").asText());
            assertEquals("user", request.path("messages").get(0).path("role").asText());
            requests.incrementAndGet();
            String model = request.path("model").asText();
            String payload = switch (model) {
                case "working" -> """
                        {"choices":[{"message":{"tool_calls":[{"function":{"name":"availability_probe"}}]}}]}
                        """;
                default -> "{\"choices\":[{\"message\":{\"content\":\"no tool call\"}}]}";
            };
            byte[] body = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            OpenAiModelsValidationService service = new OpenAiModelsValidationService();
            service.objectMapper = mapper;
            service.chatCompletionsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions";

            OpenAiModelsValidationResponse result = service.validate(
                    List.of("working", "wrong-response"), "test-key");

            assertEquals(List.of("working", "wrong-response"), result.models());
            assertEquals(2, result.checked());
            assertEquals(0, result.inconclusive());
            assertEquals(2, requests.get());

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.openAiModelsValidationService = service;
            Response response = resource.validateOpenAiModels(
                    new OpenAiModelsValidationRequest(List.of("working", "wrong-response"), "test-key",
                            "http://127.0.0.1:" + server.getAddress().getPort()));
            assertEquals(200, response.getStatus());
            assertEquals(new OpenAiModelsValidationResponse(List.of("working", "wrong-response"), 2, 0), response.getEntity());
            assertEquals(400, resource.validateOpenAiModels(
                    new OpenAiModelsValidationRequest(List.of("bad model"), "test-key", "")).getStatus());
            assertEquals(400, resource.validateOpenAiModels(
                    new OpenAiModelsValidationRequest(List.of("working"), "", "")).getStatus());
            assertEquals(4, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void normalizesBaseUrlsAndRejectsCrossProviderRouting() {
        String fallback = "https://api.openai.com/v1";
        assertEquals(fallback, OpenAiModelsValidationService.normalizeBaseUrl(null));
        assertEquals(fallback, OpenAiModelsValidationService.normalizeBaseUrl(" "));
        assertEquals(fallback, OpenAiModelsValidationService.normalizeBaseUrl("https://api.x.ai/v1"));
        assertEquals(fallback, OpenAiModelsValidationService.normalizeBaseUrl(
                "https://generativelanguage.googleapis.com/v1beta/"));
        assertEquals(fallback, OpenAiModelsValidationService.normalizeBaseUrl("https://api.openai.com/v1/v1/"));
        assertEquals("https://proxy.example/v1", OpenAiModelsValidationService.normalizeBaseUrl("https://proxy.example/"));
        assertEquals(fallback + "/models", OpenAiModelsValidationService.endpoint(
                null, "https://api.x.ai/v1/models", "/models"));
        assertEquals(fallback + "/models", OpenAiModelsValidationService.endpoint(
                null, "https://api.openai.com/v1/v1/models", "/models"));
        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> OpenAiModelsValidationService.normalizeBaseUrl("https://user:pass@proxy.example")).statusCode());
    }

    @Test
    void retriesOnlyUnsupportedReasoningTokenParameter() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<JsonNode> first = new AtomicReference<>();
        AtomicReference<JsonNode> second = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            int count = calls.incrementAndGet();
            (count == 1 ? first : second).set(request);
            String payload = count == 1
                    ? "{\"error\":{\"message\":\"Unsupported parameter: 'max_tokens'. Use 'max_completion_tokens' instead.\"}}"
                    : "{\"choices\":[{\"message\":{\"content\":\"pong\"}}]}";
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(count == 1 ? 400 : 200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            OpenAiModelsValidationService service = new OpenAiModelsValidationService();
            service.objectMapper = mapper;
            assertEquals(List.of("gpt-5-nano"), service.validate(List.of("gpt-5-nano"), "test-key",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/").models());
            assertEquals(2, calls.get());
            assertEquals(32, first.get().path("max_tokens").asInt());
            assertEquals(32, second.get().path("max_completion_tokens").asInt());
            assertEquals(3, second.get().size());
            assertEquals(first.get().path("messages"), second.get().path("messages"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsMissingCredentialsAndTooManyOrInvalidModelsBeforeMakingRequests() {
        OpenAiModelsValidationService service = new OpenAiModelsValidationService();
        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            tooMany.add("model-" + i);
        }

        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate(List.of("model"), "")).statusCode());
        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate(tooMany, "test-key")).statusCode());
        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate(List.of("model", "model"), "test-key")).statusCode());
        assertTrue(assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate(List.of("invalid model"), "test-key"))
                .getMessage().contains("valid model IDs"));
    }
}
