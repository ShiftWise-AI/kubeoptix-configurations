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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmModelDiscoveryServiceTest {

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
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = new ObjectMapper();
            service.openAiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.xAiModelsUrl = service.openAiModelsUrl;
            service.openAiModelsValidationService = new OpenAiModelsValidationService();
            service.openAiModelsValidationService.objectMapper = service.objectMapper;
            service.openAiModelsValidationService.chatCompletionsUrl =
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions";

            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("gpt-4.1"), 0),
                    service.discover(LlmProvider.OPENAI, "test-key"));

            body.set("");
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of(), 0),
                    service.discover(LlmProvider.OPENAI, "test-key"));

            status.set(401);
            body.set("{\"error\":\"unauthorized\"}");
            LlmModelDiscoveryException exception = assertThrows(LlmModelDiscoveryException.class,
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
            assertEquals(null, exchange.getRequestURI().getQuery());
            String payload = """
                    {"models":[
                      {"name":"models/gemini-good","supportedGenerationMethods":["generateContent"],"inputTokenLimit":32768},
                      {"name":"models/gemini-small","supportedGenerationMethods":["generateContent"],"inputTokenLimit":32767},
                      {"name":"models/gemini-embedding-001","supportedGenerationMethods":["generateContent"],"inputTokenLimit":65536},
                      {"name":"models/gemini-old","supportedGenerationMethods":["generateMessage"],"inputTokenLimit":65536},
                      {"name":"models/gemini-no-call","supportedGenerationMethods":["generateContent"],"inputTokenLimit":65536}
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
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = mapper;
            service.geminiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.geminiModelValidationService = new GeminiModelValidationService();
            service.geminiModelValidationService.objectMapper = mapper;
            service.geminiModelValidationService.modelsUrl = service.geminiModelsUrl;

            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("gemini-good"), 1),
                    service.discover(LlmProvider.GEMINI, "test-key"));
            assertEquals(2, validations.get());

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = service;
            Response response = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.GEMINI, "test-key"));
            assertEquals(200, response.getStatus());
            assertEquals(List.of("gemini-good"), response.getEntity());
            assertEquals("1", response.getHeaderString("X-LLM-Discovery-Inconclusive"));

            allUnavailable.set(true);
            assertEquals(503, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.GEMINI, "test-key")).statusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void geminiHttp400IsReportedRatherThanAnEmptyCatalog() throws Exception {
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
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = mapper;
            service.geminiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.geminiModelValidationService = new GeminiModelValidationService();
            service.geminiModelValidationService.objectMapper = mapper;
            service.geminiModelValidationService.modelsUrl = service.geminiModelsUrl;

            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.GEMINI, "test-key")).statusCode());
            validationStatus.set(404);
            assertEquals(404, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.GEMINI, "test-key")).providerStatusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void geminiPaginatesDeduplicatesAndBoundsParallelChecks() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger pages = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        CountDownLatch firstBatch = new CountDownLatch(4);
        ExecutorService serverExecutor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/models", exchange -> {
            assertEquals("secret-key", exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            int page = pages.incrementAndGet();
            if (page == 1) {
                assertEquals(null, exchange.getRequestURI().getQuery());
            } else {
                assertEquals("pageToken=next+page", exchange.getRequestURI().getRawQuery());
            }
            int first = page == 1 ? 0 : 3;
            int last = page == 1 ? 4 : 8;
            List<Map<String, Object>> entries = java.util.stream.IntStream.range(first, last)
                    .mapToObj(index -> Map.<String, Object>of("name", "models/gemini-" + index,
                            "supportedGenerationMethods", List.of("generateContent"),
                            "inputTokenLimit", 32768)).toList();
            byte[] body = mapper.writeValueAsBytes(page == 1
                    ? Map.of("models", entries, "nextPageToken", "next page") : Map.of("models", entries));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/models/", exchange -> {
            calls.incrementAndGet();
            int count = running.incrementAndGet();
            maximum.accumulateAndGet(count, Math::max);
            firstBatch.countDown();
            try {
                if (!firstBatch.await(3, TimeUnit.SECONDS)) {
                    throw new java.io.IOException("Concurrent requests did not start");
                }
                byte[] body = """
                        {"candidates":[{"content":{"parts":[{"functionCall":{"name":"availability_probe"}}]}}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                running.decrementAndGet();
                exchange.close();
            }
        });
        server.start();
        try {
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = mapper;
            service.geminiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.geminiModelValidationService = new GeminiModelValidationService();
            service.geminiModelValidationService.objectMapper = mapper;
            service.geminiModelValidationService.modelsUrl = service.geminiModelsUrl;
            long start = System.nanoTime();
            assertEquals(java.util.stream.IntStream.range(0, 8).mapToObj(i -> "gemini-" + i).toList(),
                    service.discover(LlmProvider.GEMINI, "secret-key").models());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
            assertEquals(2, pages.get());
            assertEquals(8, calls.get());
            assertEquals(4, maximum.get());
        } finally {
            server.stop(0);
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void geminiCatalogFailuresAreExplicitAndDoNotExposeCredentials() throws Exception {
        AtomicInteger status = new AtomicInteger(200);
        AtomicReference<String> payload = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            byte[] body = payload.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = new ObjectMapper();
            service.geminiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = service;
            for (int[] pair : new int[][] {{200, 502}, {401, 502}, {403, 502}, {404, 502}, {429, 429}, {503, 503}}) {
                status.set(pair[0]);
                payload.set(pair[0] == 200 ? "" : "{\"error\":\"secret-key private-response\"}");
                Response response = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.GEMINI,
                        "secret-key"));
                assertEquals(pair[1], response.getStatus());
                assertFalse(response.getEntity().toString().contains("secret-key"));
                assertFalse(response.getEntity().toString().contains("private-response"));
            }
            status.set(400);
            payload.set("{\"error\":{\"details\":[{\"reason\":\"API_KEY_INVALID\"}],\"message\":\"secret-key\"}}");
            Response invalidKey = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.GEMINI,
                    "secret-key"));
            assertEquals(502, invalidKey.getStatus());
            assertTrue(invalidKey.getEntity().toString().contains("credential rejected"));
            assertFalse(invalidKey.getEntity().toString().contains("secret-key"));
            status.set(200);
            payload.set("{\"models\":[{\"name\":\"models/gemini-test\",\"supportedGenerationMethods\":[\"generateContent\"],\"inputTokenLimit\":\"invalid\"}]}");
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.GEMINI, "secret-key")).statusCode());
            payload.set("{\"models\":[],\"nextPageToken\":\"repeat\"}");
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.GEMINI, "secret-key")).statusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void geminiCancelsObsoleteChecksAtDiscoveryDeadline() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            byte[] body = """
                    {"models":[{"name":"models/gemini-one","supportedGenerationMethods":["generateContent"]}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = new ObjectMapper();
            service.geminiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.geminiDiscoveryBudget = Duration.ofMillis(500);
            service.geminiModelValidationService = new GeminiModelValidationService() {
                @Override
                public boolean validate(String model, String credential) {
                    try {
                        Thread.sleep(10000);
                    } catch (InterruptedException exception) {
                        interrupted.countDown();
                        Thread.currentThread().interrupt();
                    }
                    return false;
                }
            };
            long start = System.nanoTime();
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.GEMINI, "test-key")).statusCode());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(3)) < 0);
            assertTrue(interrupted.await(2, TimeUnit.SECONDS));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openAiDiscoveryCountsModelsNotStartedAfterVerificationBudget() throws Exception {
        List<String> models = java.util.stream.IntStream.range(0, 21)
                .mapToObj(index -> "model-" + index).toList();
        AtomicInteger validations = new AtomicInteger();
        AtomicInteger clockReads = new AtomicInteger();
        ObjectMapper mapper = new ObjectMapper();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            byte[] body = mapper.writeValueAsBytes(Map.of("data", models));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/chat", exchange -> {
            validations.incrementAndGet();
            byte[] body = """
                    {"choices":[{"message":{"tool_calls":[{"function":{"name":"availability_probe"}}]}}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = mapper;
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            service.openAiModelsUrl = base + "/models";
            service.openAiModelsValidationService = new OpenAiModelsValidationService();
            service.openAiModelsValidationService.objectMapper = mapper;
            service.openAiModelsValidationService.chatCompletionsUrl = base + "/chat";
            service.nanoTime = () -> clockReads.getAndIncrement() < 2
                    ? 0 : java.time.Duration.ofSeconds(90).toNanos();

            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(models.subList(0, 20), 1),
                    service.discover(LlmProvider.OPENAI, "test-key"));
            assertEquals(20, validations.get());
        } finally {
            server.stop(0);
        }
    }
}
