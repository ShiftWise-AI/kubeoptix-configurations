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
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
                    {"stop_reason":"max_tokens","content":[{"type":"tool_use","name":"availability_probe","input":{}}]}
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

    @Test
    void discoversAllPagesWithoutBillableValidationRequests() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger pages = new AtomicInteger();
        AtomicInteger validations = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            assertEquals("test-key", exchange.getRequestHeaders().getFirst("x-api-key"));
            assertEquals("2023-06-01", exchange.getRequestHeaders().getFirst("anthropic-version"));
            int page = pages.incrementAndGet();
            assertEquals(page == 1 ? "limit=100" : "limit=100&after_id=claude-49",
                    exchange.getRequestURI().getRawQuery());
            List<Map<String, String>> data = java.util.stream.IntStream.range(page == 1 ? 0 : 49, page == 1 ? 50 : 100)
                    .mapToObj(index -> Map.of("id", "claude-" + index)).toList();
            byte[] body = mapper.writeValueAsBytes(Map.of("data", data, "has_more", page == 1,
                    "last_id", page == 1 ? "claude-49" : "claude-99"));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/messages", exchange -> {
            validations.incrementAndGet();
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
        });
        server.start();
        try {
            AnthropicModelValidationService anthropic = new AnthropicModelValidationService();
            anthropic.objectMapper = mapper;
            anthropic.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            LlmModelDiscoveryService discovery = new LlmModelDiscoveryService();
            discovery.anthropicModelValidationService = anthropic;
            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = discovery;
            long start = System.nanoTime();
            Response response = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.ANTHROPIC, "test-key"));
            assertEquals(200, response.getStatus());
            assertEquals(java.util.stream.IntStream.range(0, 100).mapToObj(i -> "claude-" + i).toList(),
                    response.getEntity());
            assertEquals("0", response.getHeaderString("X-LLM-Discovery-Inconclusive"));
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
            assertEquals(2, pages.get());
            assertEquals(0, validations.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void classifiesFailuresForBothOperationsWithoutExposingProviderData() throws Exception {
        AtomicInteger status = new AtomicInteger(200);
        AtomicReference<String> payload = new AtomicReference<>("");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = payload.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            AnthropicModelValidationService service = new AnthropicModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.messagesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/messages";
            for (int[] pair : new int[][] {{401, 502}, {403, 502}, {429, 429}, {408, 504}, {500, 503}, {529, 503}}) {
                status.set(pair[0]);
                payload.set("{\"error\":\"test-key private-response\"}");
                for (boolean discovery : List.of(true, false)) {
                    LlmModelDiscoveryException error = assertThrows(LlmModelDiscoveryException.class,
                            () -> { if (discovery) service.discover("test-key"); else service.validate("claude-test", "test-key"); });
                    assertEquals(pair[1], error.statusCode());
                    assertEquals(pair[0], error.providerStatusCode());
                    assertFalse(error.getMessage().contains("test-key"));
                    assertFalse(error.getMessage().contains("private-response"));
                }
            }
            status.set(200);
            for (String invalid : List.of("", "not-json", "{}", "{\"data\":[{}],\"has_more\":false}",
                    "{\"data\":[],\"has_more\":true,\"last_id\":\"same\"}",
                    "{\"data\":[{\"id\":\"test-key\"}],\"has_more\":false}")) {
                payload.set(invalid);
                assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                        () -> service.discover("test-key")).statusCode());
            }
            payload.set("{\"data\":[{\"id\":\"same\"}],\"has_more\":true,\"last_id\":\"same\"}");
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover("test-key")).statusCode());
            for (String invalid : List.of("", "not-json", "{}", "{\"stop_reason\":\"tool_use\",\"content\":[{}]}")) {
                payload.set(invalid);
                assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                        () -> service.validate("claude-test", "test-key")).statusCode());
            }
        } finally {
            server.stop(0);
        }
        AnthropicModelValidationService service = new AnthropicModelValidationService();
        service.objectMapper = new ObjectMapper();
        service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
        service.messagesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/messages";
        assertEquals(503, assertThrows(LlmModelDiscoveryException.class,
                () -> service.discover("test-key")).statusCode());
        assertEquals(503, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate("claude-test", "test-key")).statusCode());
    }

    @Test
    void enforcesTimeoutAndSharedRequestLimit() throws Exception {
        CountDownLatch entered = new CountDownLatch(AnthropicModelValidationService.MAX_CONCURRENT_REQUESTS);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        var serverExecutor = Executors.newCachedThreadPool();
        var callers = Executors.newFixedThreadPool(AnthropicModelValidationService.MAX_CONCURRENT_REQUESTS + 1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(serverExecutor);
        server.createContext("/", exchange -> {
            int count = active.incrementAndGet();
            maximum.accumulateAndGet(count, Math::max);
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
                byte[] body = "{\"data\":[],\"has_more\":false}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                active.decrementAndGet();
                exchange.close();
            }
        });
        server.start();
        try {
            AnthropicModelValidationService service = new AnthropicModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.messagesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/messages";
            service.discoveryTimeout = Duration.ofSeconds(4);
            List<Future<LlmModelDiscoveryService.DiscoveryResult>> running = java.util.stream.IntStream
                    .range(0, AnthropicModelValidationService.MAX_CONCURRENT_REQUESTS)
                    .mapToObj(i -> callers.submit(() -> service.discover("test-key"))).toList();
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            service.validationTimeout = Duration.ofMillis(150);
            long start = System.nanoTime();
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("claude-test", "test-key")).statusCode());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(2)) < 0);
            assertEquals(AnthropicModelValidationService.MAX_CONCURRENT_REQUESTS, maximum.get());
            release.countDown();
            for (Future<LlmModelDiscoveryService.DiscoveryResult> result : running) {
                assertEquals(List.of(), result.get(3, TimeUnit.SECONDS).models());
            }
            assertEquals(AnthropicModelValidationService.MAX_CONCURRENT_REQUESTS,
                    AnthropicModelValidationService.REQUEST_SLOTS.availablePermits());
        } finally {
            release.countDown();
            server.stop(0);
            callers.shutdownNow();
            serverExecutor.shutdownNow();
        }
    }

    @Test
    void timesOutSlowProviderRequests() throws Exception {
        var executor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            try {
                exchange.sendResponseHeaders(200, 30);
                exchange.getResponseBody().flush();
                Thread.sleep(1000);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            AnthropicModelValidationService service = new AnthropicModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.messagesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/messages";
            service.discoveryTimeout = Duration.ofMillis(150);
            service.validationTimeout = Duration.ofMillis(150);
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover("test-key")).statusCode());
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("claude-test", "test-key")).statusCode());
        } finally {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void cancellingObsoleteDiscoveryReleasesItsRequestSlot() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        var executor = Executors.newCachedThreadPool();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.createContext("/models", exchange -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();
        try {
            AnthropicModelValidationService service = new AnthropicModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            Future<?> work = executor.submit(() -> service.discover("test-key"));
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertTrue(work.cancel(true));
            assertTrue(AnthropicModelValidationService.REQUEST_SLOTS.tryAcquire(
                    AnthropicModelValidationService.MAX_CONCURRENT_REQUESTS, 2, TimeUnit.SECONDS));
            AnthropicModelValidationService.REQUEST_SLOTS.release(AnthropicModelValidationService.MAX_CONCURRENT_REQUESTS);
        } finally {
            release.countDown();
            server.stop(0);
            executor.shutdownNow();
        }
    }
}
