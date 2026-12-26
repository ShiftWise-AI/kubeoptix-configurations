package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiIntegrationTest {
    private static final String KEY = "secret-key";
    private static final String TOOL_RESPONSE =
            "{\"choices\":[{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"availability_probe\"}}]}}]}";

    @Test
    void catalogAndValidationClassifyFailuresWithoutExposingProviderResponses() throws Exception {
        AtomicInteger status = new AtomicInteger(200);
        AtomicReference<String> payload = new AtomicReference<>("");
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            assertEquals("Bearer " + KEY, exchange.getRequestHeaders().getFirst("Authorization"));
            requests.incrementAndGet();
            byte[] bytes = payload.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            OpenAiModelsValidationService service = service(server);
            String url = url(server);
            for (int[] pair : new int[][] {{400, 502}, {401, 502}, {403, 502}, {404, 502},
                    {408, 504}, {429, 429}, {500, 503}, {503, 503}, {504, 504}}) {
                status.set(pair[0]);
                payload.set("{\"error\":\"secret-key private-response\"}");
                LlmModelDiscoveryException discovery = assertThrows(LlmModelDiscoveryException.class,
                        () -> service.discover(url, KEY));
                LlmModelDiscoveryException validation = assertThrows(LlmModelDiscoveryException.class,
                        () -> service.validate(List.of("gpt-test"), KEY));
                for (LlmModelDiscoveryException failure : List.of(discovery, validation)) {
                    assertEquals(pair[1], failure.statusCode());
                    assertEquals(pair[0], failure.providerStatusCode());
                    assertFalse(failure.getMessage().contains(KEY));
                    assertFalse(failure.getMessage().contains("private-response"));
                }
            }
            status.set(200);
            for (String invalid : List.of("", "not-json", "{}", "{\"data\":[{\"id\":42}]}",
                    "{\"data\":[{\"id\":\"secret-key\"}]}")) {
                payload.set(invalid);
                assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                        () -> service.discover(url, KEY)).statusCode());
            }
            for (String invalid : List.of("", "not-json", "{}", "{\"choices\":[]}",
                    "{\"choices\":[{\"message\":{}}]}",
                    "{\"choices\":[{\"message\":{\"tool_calls\":\"invalid\"}}]}")) {
                payload.set(invalid);
                assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                        () -> service.validate(List.of("gpt-test"), KEY)).statusCode());
            }
            payload.set("""
                    {"data":[{"id":"gpt-4.1"},{"id":"text-embedding-3-small"},{"id":"gpt-4.1"},
                    {"id":"whisper-1"},{"id":"gpt-image-1"},{"id":"o3"}]}
                    """);
            assertEquals(List.of("gpt-4.1", "o3"), service.discover(url, KEY).models());
            payload.set(TOOL_RESPONSE);
            assertEquals(new OpenAiModelsValidationResponse(List.of("gpt-test"), 1, 0),
                    service.validate(List.of("gpt-test"), KEY));
            int callsBeforeInvalid = requests.get();
            assertEquals(400, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate(List.of("gpt-test"), "bad\nkey")).statusCode());
            assertEquals(callsBeforeInvalid, requests.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void timeoutsAndUnavailableServicesAreExplicit() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService workers = Executors.newCachedThreadPool();
        server.setExecutor(workers);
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
        OpenAiModelsValidationService service = service(server);
        try {
            service.requestTimeout = Duration.ofMillis(150);
            service.operationTimeout = Duration.ofMillis(500);
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(url(server), KEY)).statusCode());
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate(List.of("gpt-test"), KEY)).statusCode());
        } finally {
            release.countDown();
            server.stop(0);
            workers.shutdownNow();
        }
        assertEquals(503, assertThrows(LlmModelDiscoveryException.class,
                () -> service.discover(url(server), KEY)).statusCode());
        assertEquals(503, assertThrows(LlmModelDiscoveryException.class,
                () -> service.validate(List.of("gpt-test"), KEY)).statusCode());
    }

    @Test
    void validationBoundsParallelismAndCancelsQueuedWorkAfterFailure() throws Exception {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger status = new AtomicInteger(200);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService workers = Executors.newCachedThreadPool();
        server.setExecutor(workers);
        server.createContext("/", exchange -> {
            int current = active.incrementAndGet();
            peak.accumulateAndGet(current, Math::max);
            calls.incrementAndGet();
            try {
                Thread.sleep(100);
                byte[] bytes = TOOL_RESPONSE.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status.get(), bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                active.decrementAndGet();
                exchange.close();
            }

        });
        server.start();
        try {
            OpenAiModelsValidationService service = service(server);
            List<String> models = java.util.stream.IntStream.range(0, 12).mapToObj(i -> "gpt-" + i).toList();
            long start = System.nanoTime();
            assertEquals(models, service.validate(models, KEY).models());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(5)) < 0);
            assertEquals(12, calls.get());
            assertTrue(peak.get() <= 4);
            assertTrue(peak.get() > 1);
            calls.set(0);
            status.set(401);
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> service.validate(models, KEY)).statusCode());
            assertTrue(calls.get() < models.size());
        } finally {
            server.stop(0);
            workers.shutdownNow();
        }
    }

    @Test
    void concurrentOperationsShareCapacityAndWaitWithinTheirDeadline() throws Exception {
        CountDownLatch firstRequests = new CountDownLatch(OpenAiModelsValidationService.MAX_CONCURRENT_REQUESTS);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        ExecutorService workers = Executors.newCachedThreadPool();
        ExecutorService clients = Executors.newFixedThreadPool(2);
        server.setExecutor(workers);
        server.createContext("/", exchange -> {
            int current = active.incrementAndGet();
            peak.accumulateAndGet(current, Math::max);
            calls.incrementAndGet();
            firstRequests.countDown();
            try {
                release.await(3, TimeUnit.SECONDS);
                byte[] bytes = TOOL_RESPONSE.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                active.decrementAndGet();
                exchange.close();
            }
        });
        server.start();
        try {
            OpenAiModelsValidationService service = service(server);
            var validation = clients.submit(() -> service.validate(
                    List.of("gpt-1", "gpt-2", "gpt-3", "gpt-4"), KEY));
            assertTrue(firstRequests.await(3, TimeUnit.SECONDS));
            OpenAiModelsValidationService waiting = service(server);
            waiting.operationTimeout = Duration.ofMillis(200);
            long start = System.nanoTime();
            assertEquals(504, assertThrows(LlmModelDiscoveryException.class,
                    () -> waiting.discover(url(server), KEY)).statusCode());
            assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(2)) < 0);
            assertEquals(4, calls.get());
            assertEquals(4, peak.get());
            release.countDown();
            assertEquals(4, validation.get(3, TimeUnit.SECONDS).checked());
        } finally {
            release.countDown();
            server.stop(0);
            clients.shutdownNow();
            workers.shutdownNow();
        }
    }

    @Test
    void endpointsUseRequestedOpenAiBaseUrlAndKeepAzureSeparate() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            String payload = exchange.getRequestMethod().equals("GET")
                    ? "{\"data\":[{\"id\":\"gpt-test\"}]}" : TOOL_RESPONSE;
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            OpenAiModelsValidationService service = service(server);
            LlmModelDiscoveryService discovery = new LlmModelDiscoveryService();
            discovery.openAiModelsValidationService = service;
            discovery.openAiModelsUrl = url(server);
            SystemSettingsResource resource = new SystemSettingsResource();
            resource.llmModelDiscoveryService = discovery;
            resource.openAiModelsValidationService = service;
            Response catalog = resource.discoverLlmModels(new LlmModelDiscoveryRequest(
                    LlmProvider.OPENAI, KEY, url(server)));
            assertEquals(200, catalog.getStatus());
            assertEquals(List.of("gpt-test"), catalog.getEntity());
            Response validation = resource.validateOpenAiModels(
                    new OpenAiModelsValidationRequest(List.of("gpt-test"), KEY, url(server)));
            assertEquals(200, validation.getStatus());
            assertEquals(new OpenAiModelsValidationResponse(List.of("gpt-test"), 1, 0), validation.getEntity());
            assertEquals(400, resource.discoverLlmModels(new LlmModelDiscoveryRequest(
                    LlmProvider.AZURE_OPENAI, KEY, url(server))).getStatus());
            assertEquals(2, calls.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void discoveryPaginatesAndFiltersOnlyExplicitlyIncompatibleOrUnavailableModels() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/models", exchange -> {
            assertEquals("Bearer " + KEY, exchange.getRequestHeaders().getFirst("Authorization"));
            int page = calls.incrementAndGet();
            if (page == 2) {
                assertEquals("after=page-1", exchange.getRequestURI().getRawQuery());
            }
            String payload = page == 1 ? """
                    {"has_more":true,"last_id":"page-1","data":[
                    {"id":"models/gpt-5-nano"},{"id":"o1-preview"},{"id":"gpt-4-turbo"},
                    {"id":"text-davinci-003"},{"id":"babbage-002"},
                    {"id":"gpt-embedding"},{"id":"whisper-1"},{"id":"tts-1"},{"id":"dall-e-3"},
                    {"id":"moderation-latest"},{"id":"audio-only"},{"id":"realtime-1"},
                    {"id":"image-1"},{"id":"video-1"},{"id":"sora-1"},{"id":"transcribe-1"}]}
                    """ : """
                    {"has_more":false,"data":[{"id":"gpt-5-nano"},{"id":"o3-mini"},{"id":"o4"},
                    {"id":"active-legacy-name","description":"Replaces legacy models."},
                    {"id":"retired","status":"MODEL_RETIRED"},{"id":"disabled","available":false},
                    {"id":"old","is_deprecated":true},{"id":"gone","description":"This model is discontinued."}]}
                    """;
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            OpenAiModelsValidationService service = service(server);
            LlmModelDiscoveryService discovery = new LlmModelDiscoveryService();
            discovery.openAiModelsValidationService = service;
            assertEquals(List.of("gpt-5-nano", "o1-preview", "gpt-4-turbo", "text-davinci-003",
                    "babbage-002", "o3-mini", "o4", "active-legacy-name"),
                    discovery.discover(LlmProvider.OPENAI, KEY,
                            "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/v1/").models());
            assertEquals(2, calls.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void providerDetailsAreSanitizedForDiscoveryAndValidation() throws Exception {
        AtomicInteger status = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String payload = "{\"error\":{\"message\":\"Provider detail secret-key Bearer secret-key\"}}";
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            OpenAiModelsValidationService service = service(server);
            for (int code : List.of(400, 401, 403, 404, 500)) {
                status.set(code);
                for (LlmModelDiscoveryException error : List.of(
                        assertThrows(LlmModelDiscoveryException.class, () -> service.discover(url(server), KEY)),
                        assertThrows(LlmModelDiscoveryException.class,
                                () -> service.validate(List.of("gpt-test"), KEY)))) {
                    assertEquals(code, error.providerStatusCode());
                    assertTrue(error.getMessage().contains("Provider detail"));
                    assertTrue(error.getMessage().contains("HTTP " + code));
                    assertFalse(error.getMessage().contains(KEY));
                }
            }
        } finally {
            server.stop(0);
        }
    }

    private static OpenAiModelsValidationService service(HttpServer server) {
        OpenAiModelsValidationService service = new OpenAiModelsValidationService();
        service.objectMapper = new ObjectMapper();
        service.chatCompletionsUrl = url(server);
        return service;
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/";
    }
}
