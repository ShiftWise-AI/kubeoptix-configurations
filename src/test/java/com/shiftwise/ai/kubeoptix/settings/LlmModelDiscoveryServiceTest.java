package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmModelDiscoveryServiceTest {

    private LlmModelDiscoveryService service(ObjectMapper mapper, String base) {
        LlmCatalogClient client = new LlmCatalogClient();
        client.mapper = mapper;
        OpenAiDiscoveryAdapter openAi = new OpenAiDiscoveryAdapter();
        openAi.catalogClient = client;
        openAi.modelsUrl = base + "/models";
        openAi.validation = new OpenAiModelsValidationService();
        openAi.validation.objectMapper = mapper;
        openAi.validation.chatCompletionsUrl = base + "/chat/completions";
        GeminiDiscoveryAdapter gemini = new GeminiDiscoveryAdapter();
        gemini.catalogClient = client;
        gemini.mapper = mapper;
        gemini.modelsUrl = base + "/models";
        gemini.validation = new GeminiModelValidationService();
        gemini.validation.objectMapper = mapper;
        gemini.validation.modelsUrl = gemini.modelsUrl;
        XAiDiscoveryAdapter xai = new XAiDiscoveryAdapter();
        xai.catalogClient = client;
        xai.mapper = mapper;
        xai.modelsUrl = base + "/models";
        LlmModelDiscoveryService service = new LlmModelDiscoveryService();
        service.adapters = Map.of(LlmProvider.OPENAI, openAi, LlmProvider.GEMINI, gemini,
                LlmProvider.XAI, xai, LlmProvider.AZURE_OPENAI, new AzureOpenAiDiscoveryAdapter(),
                LlmProvider.CURSOR, new CursorDiscoveryAdapter());
        return service;
    }

    @Test
    void detailedResultSeparatesUnstartedFromInconclusiveChecks() {
        var partial = LlmModelDiscoveryDetailsResponse.from(LlmProvider.GEMINI,
                new LlmModelDiscoveryService.DiscoveryResult(List.of("confirmed"), 3, 2, 2));
        assertEquals(2, partial.checked());
        assertEquals(1, partial.inconclusive());
        assertEquals(2, partial.notStarted());
        assertEquals("partial", partial.state());
        assertEquals("deadline", partial.reason());

        var empty = LlmModelDiscoveryDetailsResponse.from(LlmProvider.GEMINI,
                new LlmModelDiscoveryService.DiscoveryResult(List.of(), 0, 0, 0));
        assertEquals("unconfirmed", empty.state());
        assertEquals("empty_catalog", empty.reason());
    }

    @Test
    void discoversModelsAndReturnsEmptyListOrProviderError() throws Exception {
        AtomicInteger status = new AtomicInteger(200);
        AtomicReference<String> body = new AtomicReference<>("{\"data\":[{\"id\":\"gpt-4.1\"}]}");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            byte[] response = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.createContext("/chat/completions", exchange -> {
            JsonNode request = new ObjectMapper().readTree(exchange.getRequestBody());
            String payload = request.path("model").asText().equals("gpt-4.1")
                    ? "{\"choices\":[{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"availability_probe\"}}]}}]}"
                    : "{\"choices\":[{\"message\":{\"content\":\"no tool call\"}}]}";
            byte[] response = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            LlmModelDiscoveryService service = service(new ObjectMapper(),
                    "http://127.0.0.1:" + server.getAddress().getPort());

            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("gpt-4.1"), 0, 1, 0),
                    service.discover(LlmProvider.OPENAI, "test-key"));

            body.set("");
            LlmModelDiscoveryException exception = assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.OPENAI, "test-key"));
            assertEquals(502, exception.statusCode());

            body.set("{\"data\":[]}");
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of(), 0, 0, 0),
                    service.discover(LlmProvider.OPENAI, "test-key"));

            status.set(401);
            body.set("{\"error\":\"unauthorized\"}");
            exception = assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.OPENAI, "test-key"));
            assertEquals(502, exception.statusCode());
            assertTrue(exception.getMessage().contains("HTTP 401"));

            status.set(400);
            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = service;
            Response response = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.XAI, "test-key"));
            assertEquals(502, response.getStatus());
            String error = (String) ((Map<?, ?>) response.getEntity()).get("error");
            assertTrue(error.contains("xai"));
            assertTrue(error.contains("HTTP 400"));
            assertFalse(error.contains("test-key"));

            status.set(200);
            body.set("{\"unexpected\":\"format\"}");
            exception = assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.XAI, "test-key"));
            assertEquals(502, exception.statusCode());

            exception = assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.AZURE_OPENAI, "test-key"));
            assertEquals(400, exception.statusCode());
            assertTrue(exception.getMessage().contains("configure the deployment name manually"));

            exception = assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.CURSOR, "test-key"));
            assertEquals(400, exception.statusCode());
            assertTrue(exception.getMessage().contains("Cursor model discovery is unavailable"));
            assertTrue(exception.getMessage().contains("not assumed to be an OpenAI-compatible API"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void geminiDiscoveryFiltersMetadataAndRequiresAnAvailableFunctionCallingModel() throws Exception {
        AtomicInteger validations = new AtomicInteger();
        AtomicBoolean allUnavailable = new AtomicBoolean();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            assertEquals("test-key", exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            assertNull(exchange.getRequestURI().getQuery());
            String payload = """
                    {"models":[
                      {"name":"models/gemini-good","supportedGenerationMethods":["generateContent"],"inputTokenLimit":32768},
                      {"name":"models/gemini-small","supportedGenerationMethods":["generateContent"],"inputTokenLimit":32767},
                      {"name":"models/gemini-embedding-001","supportedGenerationMethods":["generateContent"],"inputTokenLimit":65536},
                      {"name":"models/gemini-old","supportedGenerationMethods":["generateMessage"],"inputTokenLimit":65536},
                      {"name":"models/gemini-no-call","supportedGenerationMethods":["generateContent"],"inputTokenLimit":65536},
                      {"name":"models/gemini-stale","supportedGenerationMethods":["generateContent"],"inputTokenLimit":65536},
                      {"name":"models/gemini-unavailable","supportedGenerationMethods":["generateContent"],"inputTokenLimit":65536}
                    ]}
                    """;
            byte[] body = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/models/", exchange -> {
            validations.incrementAndGet();
            assertEquals("test-key", exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            String path = exchange.getRequestURI().getPath();
            if (allUnavailable.get()) {
                exchange.sendResponseHeaders(503, -1);
            } else if (path.contains("gemini-stale")) {
                exchange.sendResponseHeaders(404, -1);
            } else if (path.contains("gemini-unavailable")) {
                exchange.sendResponseHeaders(503, -1);
            } else {
                String payload = path.contains("gemini-good")
                        ? "{\"candidates\":[{\"content\":{\"parts\":[{\"functionCall\":{\"name\":\"availability_probe\"}}]}}]}"
                        : "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"no function call\"}]}}]}";
                byte[] body = payload.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.start();
        try {
            ObjectMapper mapper = new ObjectMapper();
            LlmModelDiscoveryService service = service(mapper, "http://127.0.0.1:" + server.getAddress().getPort());

            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("gemini-good"), 3, 4, 0),
                    service.discover(LlmProvider.GEMINI, "test-key"));
            assertEquals(4, validations.get());

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = service;
            Response response = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.GEMINI, "test-key"));
            assertEquals(200, response.getStatus());
            assertEquals(List.of("gemini-good"), response.getEntity());
            assertEquals("3", response.getHeaderString("X-LLM-Discovery-Inconclusive"));

            allUnavailable.set(true);
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of(), 4, 4, 0),
                    service.discover(LlmProvider.GEMINI, "test-key"));

            allUnavailable.set(false);
            GeminiDiscoveryAdapter gemini = (GeminiDiscoveryAdapter) service.adapters.get(LlmProvider.GEMINI);
            gemini.validation = new GeminiModelValidationService() {
                @Override
                public boolean validate(String model, String credential) {
                    if (model.equals("gemini-no-call")) {
                        throw new LlmModelDiscoveryException(502, "Validation timed out",
                                new java.net.http.HttpTimeoutException("timed out"));
                    }
                    return model.equals("gemini-good");
                }
            };
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("gemini-good"), 3, 4, 0),
                    service.discover(LlmProvider.GEMINI, "test-key"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void geminiHttp400IsInconclusiveRatherThanAnIncompatibilityVerdict() throws Exception {
        AtomicInteger validationStatus = new AtomicInteger(400);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            byte[] body = """
                    {"models":[{"name":"models/gemini-check","supportedGenerationMethods":["generateContent"],"inputTokenLimit":32768}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/models/", exchange -> {
            exchange.sendResponseHeaders(validationStatus.get(), -1);
            exchange.close();
        });
        server.start();
        try {
            ObjectMapper mapper = new ObjectMapper();
            LlmModelDiscoveryService service = service(mapper, "http://127.0.0.1:" + server.getAddress().getPort());

            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of(), 1, 1, 0),
                    service.discover(LlmProvider.GEMINI, "test-key"));
            validationStatus.set(429);
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of(), 1, 1, 0),
                    service.discover(LlmProvider.GEMINI, "test-key"));
            validationStatus.set(401);
            assertEquals(401, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.GEMINI, "test-key")).providerStatusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void deadlineCancelsRunningValidationAndCountsUnstartedModels() throws Exception {
        var interrupted = new java.util.concurrent.CountDownLatch(1);
        LlmDiscoveryAdapter adapter = new LlmDiscoveryAdapter() {
            public LlmProvider provider() { return LlmProvider.GEMINI; }
            public List<String> catalog(String credential) { return List.of("first", "slow", "unstarted"); }
            public boolean isInconclusive(LlmModelDiscoveryException exception) { return false; }
            public ValidationOutcome validate(String model, String credential) {
                if (model.equals("first")) return ValidationOutcome.CONFIRMED;
                try {
                    new java.util.concurrent.CountDownLatch(1).await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    interrupted.countDown();
                }
                return ValidationOutcome.INCONCLUSIVE;
            }
        };
        LlmModelDiscoveryService service = new LlmModelDiscoveryService();
        service.adapters = Map.of(adapter.provider(), adapter);
        service.budget = java.time.Duration.ofMillis(400);
        long start = System.nanoTime();
        assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("first"), 2, 2, 1),
                service.discover(LlmProvider.GEMINI, "test-key"));
        assertTrue(java.time.Duration.ofNanos(System.nanoTime() - start).toMillis() < 2400);
        assertTrue(interrupted.await(1, java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test
    void deadlineIncludesCatalogAndCancelsIt() throws Exception {
        var interrupted = new java.util.concurrent.CountDownLatch(1);
        LlmDiscoveryAdapter adapter = new LlmDiscoveryAdapter() {
            public LlmProvider provider() { return LlmProvider.GEMINI; }
            public boolean isInconclusive(LlmModelDiscoveryException exception) { return false; }
            public List<String> catalog(String credential) {
                try {
                    new java.util.concurrent.CountDownLatch(1).await();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    interrupted.countDown();
                }
                return List.of();
            }
            public ValidationOutcome validate(String model, String credential) { throw new AssertionError(); }
        };
        LlmModelDiscoveryService service = new LlmModelDiscoveryService();
        service.adapters = Map.of(adapter.provider(), adapter);
        service.budget = java.time.Duration.ofMillis(200);
        assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                () -> service.discover(LlmProvider.GEMINI, "test-key")).statusCode());
        assertTrue(interrupted.await(1, java.util.concurrent.TimeUnit.SECONDS));
    }
}
