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

class GeminiModelValidationServiceTest {
    @Test
    void confirmsFunctionCallsAndReportsFailures() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            assertEquals("test-key", exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            assertEquals("availability_probe",
                    request.path("tools").get(0).path("functionDeclarations").get(0).path("name").asText());
            assertEquals("ANY", request.path("toolConfig").path("functionCallingConfig").path("mode").asText());
            requests.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            int status = path.contains("rate-limited") ? 429 : path.contains("forbidden") ? 403
                    : path.contains("bad-key") ? 400 : 200;
            String response = path.contains("working") ? """
                    {"candidates":[{"content":{"parts":[{"functionCall":{"name":"availability_probe","args":{"status":"ok"}}}]}}]}
                    """ : path.contains("malformed") ? "not-json"
                    : path.contains("bad-key") ? "{\"error\":{\"details\":[{\"reason\":\"API_KEY_INVALID\"}]}}" : """
                    {"candidates":[{"content":{"parts":[{"text":"no function call"}]}}]}
                    """;
            byte[] body = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            GeminiModelValidationService service = new GeminiModelValidationService();
            service.objectMapper = mapper;
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";

            assertTrue(service.validate("working", "test-key"));
            assertFalse(service.validate("no-call", "test-key"));
            assertEquals(429, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("rate-limited", "test-key")).statusCode());
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("forbidden", "test-key")).statusCode());
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("malformed", "test-key")).statusCode());
            assertThrows(LlmAuthenticationException.class, () -> service.validate("bad-key", "test-key"));

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.geminiModelValidationService = service;
            Response valid = resource.validateGeminiModel(new GeminiModelValidationRequest("working", "test-key"));
            assertEquals(200, valid.getStatus());
            assertEquals(Map.of("valid", true, "inconclusive", false), valid.getEntity());
            Response inconclusive = resource.validateGeminiModel(new GeminiModelValidationRequest("no-call", "test-key"));
            assertEquals(Map.of("valid", false, "inconclusive", true), inconclusive.getEntity());
            assertEquals(400, resource.validateGeminiModel(new GeminiModelValidationRequest("working", "")).getStatus());
            assertEquals(8, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsInvalidInputWithoutContactingProvider() {
        GeminiModelValidationService service = new GeminiModelValidationService();
        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate("gemini-2.5-flash", "")).statusCode());
        assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate("../model", "test-key")).statusCode());
    }
}
