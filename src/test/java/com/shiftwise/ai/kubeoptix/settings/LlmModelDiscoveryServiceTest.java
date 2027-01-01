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
        com.sun.net.httpserver.HttpHandler catalogHandler = exchange -> {
            byte[] response = body.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        };
        server.createContext("/models", catalogHandler);
        server.createContext("/v1/models", catalogHandler);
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
            service.xAiModelValidationService = new XAiModelValidationService();
            service.xAiModelValidationService.objectMapper = service.objectMapper;
            service.xAiModelValidationService.modelsUrl = java.util.Optional.of(service.openAiModelsUrl);
            service.openAiModelsValidationService = new OpenAiModelsValidationService();
            service.openAiModelsValidationService.objectMapper = service.objectMapper;
            service.openAiModelsValidationService.chatCompletionsUrl =
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions";

            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("gpt-4.1"), 0),
                    service.discover(LlmProvider.OPENAI, "test-key"));

            body.set("");
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.OPENAI, "test-key")).statusCode());

            status.set(401);
            body.set("{\"error\":\"unauthorized\"}");
            LlmModelDiscoveryException exception = assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.OPENAI, "test-key"));
            assertEquals(502, exception.statusCode());
            assertTrue(exception.getMessage().contains("HTTP 401"));

            status.set(400);
            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = service;
            Response response = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.XAI, "test-key",
                    "http://127.0.0.1:" + server.getAddress().getPort()));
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
    void geminiDiscoveryFiltersOnlyUnsupportedModalitiesAndRetiredModels() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            assertEquals("test-key", exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            assertEquals("pageSize=1000", exchange.getRequestURI().getQuery());
            String payload = """
                    {"models":[
                      {"name":"models/gemini-good","supportedGenerationMethods":["generateContent"],"inputTokenLimit":32768},
                      {"name":"models/gemini-2.5-flash-lite","supportedGenerationMethods":["generateContent"],"inputTokenLimit":10},
                      {"name":"models/gemini-3-preview","supportedGenerationMethods":["generateContent"],"description":"Replaces legacy models."},
                      {"name":"models/gemini-4-pro","supportedGenerationMethods":["generateContent"]},
                      {"name":"models/gemini-embedding-001","supportedGenerationMethods":["generateContent"],"inputTokenLimit":65536},
                      {"name":"models/aqa","supportedGenerationMethods":["generateContent"]},
                      {"name":"models/imagen-3","supportedGenerationMethods":["generateContent"]},
                      {"name":"models/veo-3","supportedGenerationMethods":["generateContent"]},
                      {"name":"models/gemini-tts","supportedGenerationMethods":["generateContent"]},
                      {"name":"models/gemini-audio","supportedGenerationMethods":["generateContent"]},
                      {"name":"models/whisper","supportedGenerationMethods":["generateContent"]},
                      {"name":"models/robotics","supportedGenerationMethods":["generateContent"]},
                      {"name":"models/gemini-old","supportedGenerationMethods":["generateMessage"]},
                      {"name":"models/gemini-retired","supportedGenerationMethods":["generateContent"],"deprecated":true},
                      {"name":"models/gemini-legacy","supportedGenerationMethods":["generateContent"],"status":"LEGACY"},
                      {"name":"models/gemini-retired-status","supportedGenerationMethods":["generateContent"],"state":"MODEL_STATE_RETIRED"},
                      {"name":"models/gemini-unavailable","supportedGenerationMethods":["generateContent"],"available":false},
                      {"name":"models/gemini-discontinued","supportedGenerationMethods":["generateContent"],"description":"This model is discontinued."},
                      {"name":"models/gemini-no-methods"}
                    ]}
                    """;
            byte[] body = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            ObjectMapper mapper = new ObjectMapper();
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = mapper;
            service.geminiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            List<String> expected = List.of("gemini-good", "gemini-2.5-flash-lite", "gemini-3-preview", "gemini-4-pro");
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(expected, 0),
                    service.discover(LlmProvider.GEMINI, "test-key"));

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = service;
            Response response = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.GEMINI, "test-key"));
            assertEquals(200, response.getStatus());
            assertEquals(expected, response.getEntity());
            assertEquals("0", response.getHeaderString("X-LLM-Discovery-Inconclusive"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void geminiHttp400And404IncludeSanitizedProviderDetails() throws Exception {
        AtomicInteger status = new AtomicInteger(400);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            byte[] body = """
                    {"error":{"message":"Provider detail secret-key"}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            ObjectMapper mapper = new ObjectMapper();
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = mapper;
            service.geminiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            for (int code : List.of(400, 404)) {
                status.set(code);
                LlmModelDiscoveryException error = assertThrows(LlmModelDiscoveryException.class,
                        () -> service.discover(LlmProvider.GEMINI, "secret-key"));
                assertEquals(code, error.providerStatusCode());
                assertTrue(error.getMessage().contains("Provider detail"));
                assertFalse(error.getMessage().contains("secret-key"));
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void geminiPaginatesAndDeduplicatesWithoutGenerationRequests() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger pages = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            assertEquals("secret-key", exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            int page = pages.incrementAndGet();
            if (page == 1) {
                assertEquals("pageSize=1000", exchange.getRequestURI().getRawQuery());
            } else {
                assertEquals("pageSize=1000&pageToken=next+page", exchange.getRequestURI().getRawQuery());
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
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        try {
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = mapper;
            service.geminiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            long start = System.nanoTime();
            assertEquals(java.util.stream.IntStream.range(0, 8).mapToObj(i -> "gemini-" + i).toList(),
                    service.discover(LlmProvider.GEMINI, "secret-key").models());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
            assertEquals(2, pages.get());
            assertEquals(0, calls.get());
        } finally {
            server.stop(0);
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
            assertEquals(List.of("gemini-test"), service.discover(LlmProvider.GEMINI, "secret-key").models());
            payload.set("{\"models\":[],\"nextPageToken\":\"repeat\"}");
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.GEMINI, "secret-key")).statusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openAiDiscoveryUsesOneCatalogRequestWithoutValidationCalls() throws Exception {
        List<String> models = java.util.stream.IntStream.range(0, 21)
                .mapToObj(index -> "model-" + index).toList();
        AtomicInteger validations = new AtomicInteger();
        AtomicInteger catalogRequests = new AtomicInteger();
        ObjectMapper mapper = new ObjectMapper();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            catalogRequests.incrementAndGet();
            byte[] body = mapper.writeValueAsBytes(Map.of("data",
                    models.stream().map(model -> Map.of("id", model)).toList()));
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
            long start = System.nanoTime();
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(models, 0),
                    service.discover(LlmProvider.OPENAI, "test-key"));
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
            assertEquals(1, catalogRequests.get());
            assertEquals(0, validations.get());
        } finally {
            server.stop(0);
        }
    }
}
