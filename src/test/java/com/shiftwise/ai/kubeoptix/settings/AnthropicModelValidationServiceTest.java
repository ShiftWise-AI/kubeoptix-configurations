package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnthropicModelValidationServiceTest {
    @Test
    void confirmsToolCallsAndReportsFailures() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/messages", exchange -> {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            assertEquals("test-key", exchange.getRequestHeaders().getFirst("x-api-key"));
            assertEquals("2023-06-01", exchange.getRequestHeaders().getFirst("anthropic-version"));
            assertEquals("availability_probe", request.path("tools").get(0).path("name").asText());
            assertEquals("availability_probe", request.path("tool_choice").path("name").asText());
            requests.incrementAndGet();
            String model = request.path("model").asText();
            int status = model.equals("rate-limited") ? 429 : model.equals("forbidden") ? 403 : 200;
            String response = model.equals("working") ? """
                    {"stop_reason":"tool_use","content":[{"type":"tool_use","name":"availability_probe","input":{"status":"ok"}}]}
                    """ : model.equals("truncated") ? """
                    {"stop_reason":"max_tokens","content":[{"type":"tool_use","name":"availability_probe"}]}
                    """ : model.equals("malformed") ? "not-json" : """
                    {"stop_reason":"end_turn","content":[{"type":"text","text":"no tool call"}]}
                    """;
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            AnthropicModelValidationService service = new AnthropicModelValidationService();
            service.objectMapper = mapper;
            service.messagesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/messages";

            assertTrue(service.validate("working", "test-key"));
            assertFalse(service.validate("no-call", "test-key"));
            assertFalse(service.validate("truncated", "test-key"));
            assertEquals(429, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("rate-limited", "test-key")).statusCode());
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("forbidden", "test-key")).statusCode());
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("malformed", "test-key")).statusCode());

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.anthropicModelValidationService = service;
            Response valid = resource.validateAnthropicModel(new AnthropicModelValidationRequest("working", "test-key"));
            assertEquals(Map.of("valid", true, "inconclusive", false), valid.getEntity());
            Response inconclusive = resource.validateAnthropicModel(new AnthropicModelValidationRequest("no-call", "test-key"));
            assertEquals(Map.of("valid", false, "inconclusive", true), inconclusive.getEntity());
            assertEquals(400, resource.validateAnthropicModel(new AnthropicModelValidationRequest("working", "")).getStatus());
            assertEquals(8, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsInvalidInputWithoutContactingProvider() {
        AnthropicModelValidationService service = new AnthropicModelValidationService();
        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate("claude-test", "")).statusCode());
        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate("../model", "test-key")).statusCode());
    }
}
