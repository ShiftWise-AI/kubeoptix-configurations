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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiModelsValidationServiceTest {
    @Test
    void confirmsOnlyModelsThatReturnTheRequestedToolCall() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", exchange -> {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            assertEquals("Bearer test-key", exchange.getRequestHeaders().getFirst("Authorization"));
            assertEquals("availability_probe", request.path("tool_choice").path("function").path("name").asText());
            requests.incrementAndGet();
            String model = request.path("model").asText();
            int status = "rate-limited".equals(model) ? 429 : 200;
            String payload = switch (model) {
                case "working" -> """
                        {"choices":[{"message":{"tool_calls":[{"function":{"name":"availability_probe"}}]}}]}
                        """;
                case "malformed" -> "not-json";
                default -> "{\"choices\":[{\"message\":{\"content\":\"no tool call\"}}]}";
            };
            byte[] body = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            OpenAiModelsValidationService service = new OpenAiModelsValidationService();
            service.objectMapper = mapper;
            service.chatCompletionsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions";

            OpenAiModelsValidationResponse result = service.validate(
                    List.of("working", "wrong-response", "rate-limited", "malformed"), "test-key");

            assertEquals(List.of("working"), result.models());
            assertEquals(4, result.checked());
            assertEquals(3, result.inconclusive());
            assertEquals(4, requests.get());

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.openAiModelsValidationService = service;
            Response response = resource.validateOpenAiModels(
                    new OpenAiModelsValidationRequest(List.of("working", "rate-limited"), "test-key"));
            assertEquals(200, response.getStatus());
            assertEquals(new OpenAiModelsValidationResponse(List.of("working"), 2, 1), response.getEntity());
            assertEquals(400, resource.validateOpenAiModels(
                    new OpenAiModelsValidationRequest(List.of("bad model"), "test-key")).getStatus());
            assertEquals(400, resource.validateOpenAiModels(
                    new OpenAiModelsValidationRequest(List.of("working"), "")).getStatus());
            assertEquals(6, requests.get());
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
