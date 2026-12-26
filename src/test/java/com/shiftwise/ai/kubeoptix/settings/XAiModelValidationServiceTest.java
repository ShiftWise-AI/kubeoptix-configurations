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

class XAiModelValidationServiceTest {
    @Test
    void confirmsFunctionCallsAndReportsFailures() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/responses", exchange -> {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            assertEquals("Bearer test-key", exchange.getRequestHeaders().getFirst("Authorization"));
            assertEquals("availability_probe", request.path("tools").get(0).path("name").asText());
            assertEquals("availability_probe", request.path("tool_choice").path("name").asText());
            assertFalse(request.path("store").asBoolean(true));
            requests.incrementAndGet();
            String model = request.path("model").asText();
            int status = model.equals("rate-limited") ? 429 : model.equals("forbidden") ? 403
                    : model.equals("bad-key") ? 400 : 200;
            String response = model.equals("working") ? """
                    {"status":"completed","output":[{"type":"function_call","name":"availability_probe","arguments":"{\\"status\\":\\"ok\\"}"}]}
                    """ : model.equals("incomplete") ? """
                    {"status":"incomplete","output":[{"type":"function_call","name":"availability_probe"}]}
                    """ : model.equals("malformed") ? "not-json"
                    : model.equals("bad-key")
                    ? "{\"error\":\"Incorrect API key provided. You can obtain an API key from https://console.x.ai.\"}" : """
                    {"status":"completed","output":[{"type":"message"}]}
                    """;
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            XAiModelValidationService service = new XAiModelValidationService();
            service.objectMapper = mapper;
            service.responsesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/responses";

            assertTrue(service.validate("working", "test-key"));
            assertFalse(service.validate("no-call", "test-key"));
            assertFalse(service.validate("incomplete", "test-key"));
            assertEquals(429, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("rate-limited", "test-key")).statusCode());
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("forbidden", "test-key")).statusCode());
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("malformed", "test-key")).statusCode());
            assertThrows(LlmAuthenticationException.class, () -> service.validate("bad-key", "test-key"));

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.xAiModelValidationService = service;
            Response valid = resource.validateXAiModel(new XAiModelValidationRequest("working", "test-key"));
            assertEquals(Map.of("valid", true, "inconclusive", false), valid.getEntity());
            Response inconclusive = resource.validateXAiModel(new XAiModelValidationRequest("no-call", "test-key"));
            assertEquals(Map.of("valid", false, "inconclusive", true), inconclusive.getEntity());
            assertEquals(400, resource.validateXAiModel(new XAiModelValidationRequest("working", "")).getStatus());
            assertEquals(9, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsInvalidInputWithoutContactingProvider() {
        XAiModelValidationService service = new XAiModelValidationService();
        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate("grok-test", "")).statusCode());
        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate("../model", "test-key")).statusCode());
    }
}
