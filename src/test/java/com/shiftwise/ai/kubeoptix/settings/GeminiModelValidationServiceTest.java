package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeminiModelValidationServiceTest {
    @Test
    void usesMinimalPayloadAndReportsFailures() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            assertEquals("test-key", exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            assertEquals(mapper.readTree("""
                    {"contents":[{"role":"user","parts":[{"text":"ping"}]}],"generationConfig":{"maxOutputTokens":16}}
                    """), request);
            assertFalse(exchange.getRequestURI().getPath().contains("/models/models/"));
            requests.incrementAndGet();
            String path = exchange.getRequestURI().getPath();
            int status = path.contains("rate-limited") ? 429 : path.contains("forbidden") ? 403 : 200;
            String response = path.contains("working") ? """
                    {"candidates":[{"finishReason":"MAX_TOKENS"}]}
                    """ : path.contains("malformed") ? "not-json" : """
                    {"candidates":[{"finishReason":"SAFETY"}]}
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

            assertTrue(service.validate("models/working", "test-key"));
            assertTrue(service.validate("no-call", "test-key"));
            assertEquals(429, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("rate-limited", "test-key")).statusCode());
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("forbidden", "test-key")).statusCode());
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("malformed", "test-key")).statusCode());

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.geminiModelValidationService = service;
            Response valid = resource.validateGeminiModel(new GeminiModelValidationRequest("working", "test-key"));
            assertEquals(200, valid.getStatus());
            assertEquals(Map.of("valid", true, "inconclusive", false), valid.getEntity());
            Response inconclusive = resource.validateGeminiModel(new GeminiModelValidationRequest("no-call", "test-key"));
            assertEquals(Map.of("valid", true, "inconclusive", false), inconclusive.getEntity());
            assertEquals(400, resource.validateGeminiModel(new GeminiModelValidationRequest("working", "")).getStatus());
            assertEquals(7, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void usesModelSpecificThinkingConfiguration() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Map<String, JsonNode> payloads = Collections.synchronizedMap(new java.util.LinkedHashMap<>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String model = path.substring(path.lastIndexOf('/') + 1, path.indexOf(':', path.lastIndexOf('/')));
            payloads.put(model, mapper.readTree(exchange.getRequestBody()));
            byte[] body = """
                    {"candidates":[{"finishReason":"MAX_TOKENS"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            GeminiModelValidationService service = new GeminiModelValidationService();
            service.objectMapper = mapper;
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";

            for (String model : List.of(
                    "gemini-4-neon",
                    "gemini-3-preview",
                    "gemini-4-carbon",
                    "gemini-2.5-flash-preview",
                    "gemini-2.5-pro")) {
                assertTrue(service.validate(model, "test-key"));
            }

            assertEquals("LOW",
                    payloads.get("gemini-4-neon")
                            .path("generationConfig").path("thinkingConfig").path("thinkingLevel").asText());
            assertEquals("LOW",
                    payloads.get("gemini-3-preview")
                            .path("generationConfig").path("thinkingConfig").path("thinkingLevel").asText());
            assertTrue(payloads.get("gemini-4-carbon")
                    .path("generationConfig").path("thinkingConfig").isMissingNode());
            assertEquals(0, payloads.get("gemini-2.5-flash-preview")
                    .path("generationConfig").path("thinkingConfig").path("thinkingBudget").asInt());
            assertTrue(payloads.get("gemini-2.5-pro")
                    .path("generationConfig").path("thinkingConfig").isMissingNode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void retriesUnsupportedThinkingConfigurationOnceWithoutThinking() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger requests = new AtomicInteger();
        List<JsonNode> payloads = Collections.synchronizedList(new ArrayList<>());
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            payloads.add(mapper.readTree(exchange.getRequestBody()));
            int status = requests.incrementAndGet() == 1 ? 400 : 200;
            String response = status == 400
                    ? """
                      {"error":{"message":"thinkingConfig.thinkingLevel is not supported"}}
                      """
                    : """
                      {"candidates":[{"finishReason":"MAX_TOKENS"}]}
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

            assertTrue(service.validate("models/gemini-4-neon", "test-key"));
            assertEquals(2, requests.get());
            assertEquals("LOW", payloads.get(0)
                    .path("generationConfig").path("thinkingConfig").path("thinkingLevel").asText());
            assertTrue(payloads.get(1).path("generationConfig").path("thinkingConfig").isMissingNode());
            assertEquals(16, payloads.get(1).path("generationConfig").path("maxOutputTokens").asInt());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void usesDedicatedFortyFiveSecondGeminiValidationReadTimeout() {
        GeminiModelValidationService service = new GeminiModelValidationService();
        assertEquals(Duration.ofSeconds(45), service.validationReadTimeout());

        service.validationReadTimeoutMs = 12_345;
        assertEquals(Duration.ofMillis(12_345), service.validationReadTimeout());

        service.requestTimeout = Duration.ofMillis(250);
        assertEquals(Duration.ofMillis(250), service.validationReadTimeout());
    }

    @Test
    void normalizesConfiguredUrls() {
        assertEquals("https://example.com/v1beta/models",
                GeminiModelValidationService.modelsUrl("https://example.com/"));
        assertEquals("https://example.com/v1beta/models",
                GeminiModelValidationService.modelsUrl("https://example.com/v1beta/v1beta/models/models///"));
        assertEquals("https://example.com/v1beta/models",
                GeminiModelValidationService.modelsUrl("https://example.com/v1beta/"));
        assertEquals("https://example.com/models",
                GeminiModelValidationService.modelsUrl("https://example.com/models/"));
        assertThrows(IllegalArgumentException.class,
                () -> GeminiModelValidationService.modelsUrl("https://example.com/models?key=secret"));
    }

    @Test
    void reportsSanitizedProviderDetailsForBadRequestAndNotFound() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1beta/models/", exchange -> {
            int status = exchange.getRequestURI().getPath().contains("missing") ? 404 : 400;
            byte[] body = """
                    {"error":{"message":"Specific provider detail: secret-key; key=other-secret; Authorization: Bearer bearer-secret"}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            GeminiModelValidationService service = new GeminiModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1beta/models/";
            for (String model : List.of("bad", "models/missing")) {
                LlmModelDiscoveryException error = assertThrows(LlmModelDiscoveryException.class,
                        () -> service.validate(model, "secret-key"));
                assertEquals(model.contains("missing") ? 404 : 400, error.providerStatusCode());
                assertTrue(error.getMessage().contains("Specific provider detail"));
                assertTrue(error.getMessage().contains(model.contains("missing") ? "model or URL" : "payload"));
                assertFalse(error.getMessage().contains("secret-key"));
                assertFalse(error.getMessage().contains("other-secret"));
                assertFalse(error.getMessage().contains("bearer-secret"));
            }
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

    @Test
    void classifiesMalformedResponsesAuthenticationAndUnavailableService() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int status = path.contains("unauthorized") ? 401 : path.contains("unavailable") ? 503
                    : path.contains("key-invalid") ? 400 : 200;
            byte[] body = (status == 200 ? "{}" : status == 400
                    ? "{\"error\":{\"details\":[{\"reason\":\"API_KEY_INVALID\"}],\"message\":\"secret-key private-response\"}}"
                    : "{\"error\":\"secret-key private-response\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            GeminiModelValidationService service = new GeminiModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            SystemSettingsResource resource = new SystemSettingsResource();
            resource.geminiModelValidationService = service;
            for (String model : new String[] {"malformed", "unauthorized", "unavailable"}) {
                Response response = resource.validateGeminiModel(new GeminiModelValidationRequest(model, "secret-key"));
                assertEquals(model.equals("unavailable") ? 503 : 502, response.getStatus());
                assertFalse(response.getEntity().toString().contains("secret-key"));
                assertFalse(response.getEntity().toString().contains("private-response"));
            }
            Response invalidKey = resource.validateGeminiModel(new GeminiModelValidationRequest("key-invalid",
                    "secret-key"));
            assertEquals(502, invalidKey.getStatus());
            assertTrue(invalidKey.getEntity().toString().contains("credential rejected"));
            assertFalse(invalidKey.getEntity().toString().contains("secret-key"));
        } finally {
            server.stop(0);
        }
        try (ServerSocket socket = new ServerSocket(0)) {
            int unusedPort = socket.getLocalPort();
            socket.close();
            GeminiModelValidationService service = new GeminiModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + unusedPort + "/models";
            assertEquals(503, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("model", "secret-key")).statusCode());
        }
    }

    @Test
    void timesOutCatalogAndConnectionRequests() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/models", exchange -> {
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
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            GeminiModelValidationService validation = new GeminiModelValidationService();
            validation.objectMapper = new ObjectMapper();
            validation.modelsUrl = url;
            validation.requestTimeout = Duration.ofMillis(200);
            LlmModelDiscoveryService discovery = new LlmModelDiscoveryService();
            discovery.objectMapper = validation.objectMapper;
            discovery.geminiModelsUrl = url;
            discovery.geminiCatalogTimeout = Duration.ofMillis(200);
            long start = System.nanoTime();
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> validation.validate("model", "secret-key")).statusCode());
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> discovery.discover(LlmProvider.GEMINI, "secret-key")).statusCode());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(3)) < 0);
        } finally {
            release.countDown();
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
