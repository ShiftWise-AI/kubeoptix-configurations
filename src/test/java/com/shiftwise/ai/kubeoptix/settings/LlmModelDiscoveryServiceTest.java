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
import java.util.concurrent.atomic.AtomicLong;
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
        AtomicBoolean expireBudget = new AtomicBoolean();
        AtomicLong time = new AtomicLong();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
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
            if (expireBudget.get() && path.contains("gemini-good")) {
                time.set(java.time.Duration.ofSeconds(91).toNanos());
            }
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
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = mapper;
            service.geminiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.geminiModelValidationService = new GeminiModelValidationService();
            service.geminiModelValidationService.objectMapper = mapper;
            service.geminiModelValidationService.modelsUrl = service.geminiModelsUrl;

            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("gemini-good"), 2),
                    service.discover(LlmProvider.GEMINI, "test-key"));
            assertEquals(4, validations.get());

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = service;
            Response response = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.GEMINI, "test-key"));
            assertEquals(200, response.getStatus());
            assertEquals(List.of("gemini-good"), response.getEntity());
            assertEquals("2", response.getHeaderString("X-LLM-Discovery-Inconclusive"));

            allUnavailable.set(true);
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of(), 4),
                    service.discover(LlmProvider.GEMINI, "test-key"));

            allUnavailable.set(false);
            expireBudget.set(true);
            service.nanoTime = time::get;
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("gemini-good"), 3),
                    service.discover(LlmProvider.GEMINI, "test-key"));

            service.nanoTime = System::nanoTime;
            service.geminiModelValidationService = new GeminiModelValidationService() {
                @Override
                public boolean validate(String model, String credential) {
                    if (model.equals("gemini-no-call")) {
                        throw new LlmModelDiscoveryException(502, "Validation timed out",
                                new java.net.http.HttpTimeoutException("timed out"));
                    }
                    return model.equals("gemini-good");
                }
            };
            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of("gemini-good"), 3),
                    service.discover(LlmProvider.GEMINI, "test-key"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void geminiHttp400IsInconclusiveRatherThanAnIncompatibilityVerdict() throws Exception {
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
            exchange.sendResponseHeaders(400, -1);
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

            assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of(), 1),
                    service.discover(LlmProvider.GEMINI, "test-key"));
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
