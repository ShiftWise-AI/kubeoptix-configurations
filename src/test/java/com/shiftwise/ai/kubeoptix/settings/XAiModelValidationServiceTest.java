package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class XAiModelValidationServiceTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void normalizesBaseUrlsAndRejectsCrossProviderRouting() {
        assertEquals("https://api.x.ai/v1", XAiModelValidationService.normalizeBaseUrl(null));
        assertEquals("https://api.x.ai/v1", XAiModelValidationService.normalizeBaseUrl("  "));
        assertEquals("https://api.x.ai/v1", XAiModelValidationService.normalizeBaseUrl("https://api.x.ai/"));
        assertEquals("https://api.x.ai/v1", XAiModelValidationService.normalizeBaseUrl("https://api.x.ai/v1/v1/"));
        assertEquals("https://proxy.example/api/v1",
                XAiModelValidationService.normalizeBaseUrl(" https://proxy.example/api/v1/// "));
        assertEquals("https://api.x.ai/v1",
                XAiModelValidationService.normalizeBaseUrl("https://api.openai.com/v1"));
        assertEquals("https://api.x.ai/v1",
                XAiModelValidationService.normalizeBaseUrl("https://generativelanguage.googleapis.com/v1beta"));
        assertThrows(LlmModelDiscoveryException.class,
                () -> XAiModelValidationService.normalizeBaseUrl("https://user:pass@example.com/v1"));
        SystemSettings settings = new SystemSettings();
        settings.llmProvider = LlmProvider.XAI;
        settings.llmBaseUrl = "https://api.openai.com/v1";
        assertEquals("https://api.x.ai/v1", SystemSettingsRuntimeResponse.from(settings).baseUrl());
    }

    @Test
    void discoversAllCompatibleModelsWithoutGenerationProbes() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        AtomicReference<String> authorization = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            requests.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] body = """
                    {"data":[
                      {"id":"models/grok-3-mini","context_length":1},
                      {"id":"grok-3-mini"},
                      {"id":"grok-beta"},
                      {"id":"grok-fast"},
                      {"id":"grok-reasoning"},
                      {"id":"grok-vision","output_modalities":["text"]},
                      {"id":"grok-imagine","output_modalities":["text"]},
                      {"id":"grok-image","output_modalities":["image"]},
                      {"id":"grok-video"},
                      {"id":"grok-audio"},
                      {"id":"grok-tts"},
                      {"id":"grok-whisper"},
                      {"id":"grok-embedding"},
                      {"id":"grok-vision-only"},
                      {"id":"grok-old","deprecated":true},
                      {"id":"grok-retired","status":"legacy"},
                      {"id":"grok-offline","available":false}
                    ]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            XAiModelValidationService service = service(server);
            LlmModelDiscoveryService.DiscoveryResult result = service.discover("secret-key");
            assertEquals(List.of("grok-3-mini", "grok-beta", "grok-fast", "grok-reasoning",
                    "grok-vision", "grok-imagine"), result.models());
            assertEquals(0, result.inconclusive());
            assertEquals(1, requests.get());
            assertEquals("Bearer secret-key", authorization.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void validatesUsingMinimalChatPayloadAndRequestBaseUrl() throws Exception {
        AtomicReference<JsonNode> payload = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            payload.set(MAPPER.readTree(exchange.getRequestBody()));
            byte[] body = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"pong\"}}]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            XAiModelValidationService service = new XAiModelValidationService();
            service.objectMapper = MAPPER;
            SystemSettingsResource resource = new SystemSettingsResource();
            resource.xAiModelValidationService = service;
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/";
            Response response = resource.validateXAiModel(new XAiModelValidationRequest("grok-fast", "secret-key", url));
            assertEquals(200, response.getStatus());
            assertEquals(Map.of("valid", true, "inconclusive", false), response.getEntity());
            assertEquals(MAPPER.readTree("""
                    {"model":"grok-fast","messages":[{"role":"user","content":"ping"}],"max_tokens":1}
                    """), payload.get());
            assertEquals("Bearer secret-key", authorization.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void sanitizesAndClassifiesProviderErrorsForBothOperations() throws Exception {
        AtomicInteger status = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = """
                    {"error":{"message":"Bad model; secret-key Bearer another-secret api_key=other-secret"}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            XAiModelValidationService service = service(server);
            for (int[] pair : new int[][] {{400, 502}, {401, 502}, {403, 502}, {404, 502},
                    {408, 504}, {429, 429}, {500, 503}}) {
                status.set(pair[0]);
                LlmModelDiscoveryException discovery = assertThrows(LlmModelDiscoveryException.class,
                        () -> service.discover("secret-key"));
                LlmModelDiscoveryException validation = assertThrows(LlmModelDiscoveryException.class,
                        () -> service.validate("grok-fast", "secret-key"));
                for (LlmModelDiscoveryException error : List.of(discovery, validation)) {
                    assertEquals(pair[1], error.statusCode());
                    assertEquals(pair[0], error.providerStatusCode());
                    assertTrue(error.getMessage().contains("HTTP " + pair[0]));
                    assertTrue(error.getMessage().contains("Bad model"));
                    assertFalse(error.getMessage().contains("secret-key"));
                    assertFalse(error.getMessage().contains("another-secret"));
                    assertFalse(error.getMessage().contains("other-secret"));
                }
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsTimeoutsAndInvalidResponses() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try {
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            XAiModelValidationService service = service(server);
            service.discoveryTimeout = Duration.ofMillis(150);
            service.validationTimeout = Duration.ofMillis(150);
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover("secret-key")).statusCode());
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("grok-fast", "secret-key")).statusCode());
            assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("../model", "secret-key")).statusCode());
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    private static XAiModelValidationService service(HttpServer server) {
        XAiModelValidationService service = new XAiModelValidationService();
        service.objectMapper = MAPPER;
        service.configuredBaseUrl = java.util.Optional.of("http://127.0.0.1:" + server.getAddress().getPort());
        return service;
    }
}
