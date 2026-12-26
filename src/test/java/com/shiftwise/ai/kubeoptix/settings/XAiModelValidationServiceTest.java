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
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class XAiModelValidationServiceTest {
    @Test
    void discoversAndVerifiesEachDistinctCandidateOnce() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        AtomicInteger catalogs = new AtomicInteger();
        AtomicInteger generations = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            assertEquals("Bearer secret-key", exchange.getRequestHeaders().getFirst("Authorization"));
            catalogs.incrementAndGet();
            List<Map<String, Object>> entries = new java.util.ArrayList<>(
                    java.util.stream.IntStream.range(0, 10)
                            .mapToObj(i -> Map.<String, Object>of("id", "grok-" + i, "context_length", 32768))
                            .toList());
            entries.add(Map.of("id", "grok-0"));
            entries.add(Map.of("id", "grok-imagine-image"));
            entries.add(Map.of("id", "grok-small", "context_length", 32767));
            byte[] body = mapper.writeValueAsBytes(Map.of("data", entries));
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/responses", exchange -> {
            generations.incrementAndGet();
            byte[] body = """
                    {"status":"completed","output":[{"type":"function_call","name":"availability_probe"}]}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            XAiModelValidationService xai = new XAiModelValidationService();
            xai.objectMapper = mapper;
            xai.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            xai.responsesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/responses";
            LlmModelDiscoveryService discovery = new LlmModelDiscoveryService();
            discovery.xAiModelValidationService = xai;
            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = discovery;
            long start = System.nanoTime();
            Response response = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.XAI, "secret-key"));
            assertEquals(200, response.getStatus());
            assertEquals(java.util.stream.IntStream.range(0, 10).mapToObj(i -> "grok-" + i).toList(),
                    response.getEntity());
            assertEquals("0", response.getHeaderString("X-LLM-Discovery-Inconclusive"));
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
            assertEquals(1, catalogs.get());
            assertEquals(10, generations.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void classifiesCatalogAndValidationErrorsWithoutExposingProviderData() throws Exception {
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
            XAiModelValidationService service = new XAiModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.responsesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/responses";
            SystemSettingsResource resource = new SystemSettingsResource();
            resource.xAiModelValidationService = service;
            LlmModelDiscoveryService discovery = new LlmModelDiscoveryService();
            discovery.xAiModelValidationService = service;
            resource.llmModelDiscoveryService = discovery;
            for (int[] pair : new int[][] {{400, 502}, {401, 502}, {403, 502}, {404, 502},
                    {408, 504}, {429, 429}, {500, 503}, {503, 503}, {504, 504}}) {
                status.set(pair[0]);
                payload.set("{\"error\":\"secret-key private-response\"}");
                Response catalog = resource.discoverLlmModels(new LlmModelDiscoveryRequest(LlmProvider.XAI, "secret-key"));
                Response validation = resource.validateXAiModel(new XAiModelValidationRequest("grok-test", "secret-key"));
                for (Response response : List.of(catalog, validation)) {
                    assertEquals(pair[1], response.getStatus());
                    assertTrue(response.getEntity().toString().contains("HTTP " + pair[0]));
                    assertFalse(response.getEntity().toString().contains("secret-key"));
                    assertFalse(response.getEntity().toString().contains("private-response"));
                }
            }
            status.set(400);
            payload.set("{\"error\":\"Incorrect API key provided. You can obtain an API key from https://console.x.ai.\"}");
            assertTrue(assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover("secret-key")).getMessage().contains("API key was rejected"));
            status.set(200);
            for (String invalid : List.of("", "not-json", "{}", "{\"data\":[{}]}",
                    "{\"data\":[{\"id\":\"grok\",\"context_length\":\"unknown\"}]}")) {
                payload.set(invalid);
                assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                        () -> service.discover("secret-key")).statusCode());
            }
            for (String invalid : List.of("", "not-json", "{}", "{\"status\":\"completed\",\"output\":[{}]}")) {
                payload.set(invalid);
                assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                        () -> service.validate("grok-test", "secret-key")).statusCode());
            }
        } finally {
            server.stop(0);
        }
    }

    @Test
    void respectsTimeoutAndReportsUnavailableService() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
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
            XAiModelValidationService service = new XAiModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.responsesUrl = service.modelsUrl;
            service.discoveryTimeout = Duration.ofMillis(200);
            service.validationTimeout = Duration.ofMillis(200);
            long start = System.nanoTime();
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover("secret-key")).statusCode());
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("grok-test", "secret-key")).statusCode());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(3)) < 0);
        } finally {
            release.countDown();
            server.stop(0);
        }
        try (ServerSocket socket = new ServerSocket(0)) {
            int port = socket.getLocalPort();
            socket.close();
            XAiModelValidationService service = new XAiModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + port + "/models";
            service.responsesUrl = service.modelsUrl;
            assertEquals(503, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover("secret-key")).statusCode());
            assertEquals(503, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate("grok-test", "secret-key")).statusCode());
        }
    }

    @Test
    void limitsConcurrentRequestsAndReleasesCapacity() throws Exception {
        CountDownLatch entered = new CountDownLatch(XAiModelValidationService.MAX_CONCURRENT_REQUESTS);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var serverThreads = Executors.newVirtualThreadPerTaskExecutor();
                var clients = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(serverThreads);
            server.createContext("/models", exchange -> {
                requests.incrementAndGet();
                int current = active.incrementAndGet();
                peak.accumulateAndGet(current, Math::max);
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                    byte[] body = "{\"data\":[]}".getBytes(StandardCharsets.UTF_8);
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
                XAiModelValidationService service = new XAiModelValidationService();
                service.objectMapper = new ObjectMapper();
                service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
                service.discoveryTimeout = Duration.ofSeconds(5);
                var futures = java.util.stream.IntStream.range(0, 8)
                        .mapToObj(i -> clients.submit(() -> service.discover("secret-key"))).toList();
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                XAiModelValidationService limited = new XAiModelValidationService();
                limited.objectMapper = service.objectMapper;
                limited.modelsUrl = service.modelsUrl;
                limited.discoveryTimeout = Duration.ofMillis(100);
                assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                        () -> limited.discover("secret-key")).statusCode());
                assertEquals(4, requests.get());
                release.countDown();
                for (var future : futures) {
                    assertEquals(List.of(), future.get(5, TimeUnit.SECONDS).models());
                }
                assertEquals(8, requests.get());
                assertEquals(4, peak.get());
                assertEquals(4, XAiModelValidationService.REQUEST_SLOTS.availablePermits());
            } finally {
                release.countDown();
                server.stop(0);
            }
        }
    }

    @Test
    void discoveryCancelsOutstandingProbesAtItsDeadline() throws Exception {
        CountDownLatch entered = new CountDownLatch(4);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger probes = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try (var serverThreads = Executors.newVirtualThreadPerTaskExecutor()) {
            server.setExecutor(serverThreads);
            server.createContext("/models", exchange -> {
                byte[] body = """
                        {"data":[{"id":"grok-0"},{"id":"grok-1"},{"id":"grok-2"},{"id":"grok-3"},{"id":"grok-4"}]}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.createContext("/responses", exchange -> {
                probes.incrementAndGet();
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
                XAiModelValidationService service = new XAiModelValidationService();
                service.objectMapper = new ObjectMapper();
                service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
                service.responsesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/responses";
                service.verificationBudget = Duration.ofMillis(500);
                long start = System.nanoTime();
                assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of(), 5),
                        service.discover("secret-key"));
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(3)) < 0);
                assertEquals(4, probes.get());
                assertTrue(XAiModelValidationService.REQUEST_SLOTS.tryAcquire(4, 2, TimeUnit.SECONDS));
                XAiModelValidationService.REQUEST_SLOTS.release(4);
            } finally {
                release.countDown();
                server.stop(0);
            }
        }
    }

    @Test
    void discoveryTreatsProbeRejectionsAsInconclusiveAndSurfacesRateLimits() throws Exception {
        AtomicInteger probeStatus = new AtomicInteger(404);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            byte[] body = "{\"data\":[{\"id\":\"grok-test\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/responses", exchange -> {
            exchange.sendResponseHeaders(probeStatus.get(), -1);
            exchange.close();
        });
        server.start();
        try {
            XAiModelValidationService service = new XAiModelValidationService();
            service.objectMapper = new ObjectMapper();
            service.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.responsesUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/responses";
            for (int status : List.of(400, 404)) {
                probeStatus.set(status);
                assertEquals(new LlmModelDiscoveryService.DiscoveryResult(List.of(), 1),
                        service.discover("secret-key"));
            }
            probeStatus.set(429);
            assertEquals(429, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover("secret-key")).statusCode());
        } finally {
            server.stop(0);
        }
    }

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
            int status = model.equals("rate-limited") ? 429 : model.equals("forbidden") ? 403 : 200;
            String response = model.equals("working") ? """
                    {"status":"completed","output":[{"type":"function_call","name":"availability_probe","arguments":"{\\"status\\":\\"ok\\"}"}]}
                    """ : model.equals("incomplete") ? """
                    {"status":"incomplete","output":[{"type":"function_call","name":"availability_probe"}]}
                    """ : model.equals("malformed") ? "not-json" : """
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

            SystemSettingsResource resource = new SystemSettingsResource();
            resource.xAiModelValidationService = service;
            Response valid = resource.validateXAiModel(new XAiModelValidationRequest("working", "test-key"));
            assertEquals(Map.of("valid", true, "inconclusive", false), valid.getEntity());
            Response inconclusive = resource.validateXAiModel(new XAiModelValidationRequest("no-call", "test-key"));
            assertEquals(Map.of("valid", false, "inconclusive", true), inconclusive.getEntity());
            assertEquals(400, resource.validateXAiModel(new XAiModelValidationRequest("working", "")).getStatus());
            assertEquals(8, requests.get());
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
