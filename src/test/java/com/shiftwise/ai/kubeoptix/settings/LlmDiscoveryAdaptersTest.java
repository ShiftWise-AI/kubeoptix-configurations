package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmDiscoveryAdaptersTest {
    @Test
    void geminiPaginationDeduplicatesAndRejectsInvalidTokens() throws Exception {
        AtomicBoolean repeat = new AtomicBoolean();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            assertEquals("test-key", exchange.getRequestHeaders().getFirst("x-goog-api-key"));
            boolean second = exchange.getRequestURI().getQuery() != null;
            String body = second
                    ? "{\"models\":[{\"name\":\"models/gemini-a\",\"supportedGenerationMethods\":[\"generateContent\"]},"
                            + "{\"name\":\"models/gemini-b\",\"supportedGenerationMethods\":[\"generateContent\"]}]"
                            + (repeat.get() ? ",\"nextPageToken\":\"next\"" : "") + "}"
                    : "{\"models\":[{\"name\":\"models/gemini-a\",\"supportedGenerationMethods\":[\"generateContent\"]}],"
                            + "\"nextPageToken\":\"next\"}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            LlmCatalogClient client = new LlmCatalogClient();
            client.mapper = new ObjectMapper();
            GeminiDiscoveryAdapter adapter = new GeminiDiscoveryAdapter();
            adapter.catalogClient = client;
            adapter.mapper = client.mapper;
            adapter.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            assertEquals(List.of("gemini-a", "gemini-b"), adapter.catalog("test-key"));
            repeat.set(true);
            assertEquals(502, assertThrows(LlmModelDiscoveryException.class,
                    () -> adapter.catalog("test-key")).statusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anthropicPaginationIsIndependentAndDeduplicated() throws Exception {
        AtomicInteger pages = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            assertEquals("test-key", exchange.getRequestHeaders().getFirst("x-api-key"));
            assertEquals("2023-06-01", exchange.getRequestHeaders().getFirst("anthropic-version"));
            int page = pages.getAndIncrement();
            if (page == 1) assertEquals("after_id=cursor", exchange.getRequestURI().getQuery());
            String body = page == 0
                    ? "{\"data\":[{\"id\":\"claude-a\"}],\"has_more\":true,\"last_id\":\"cursor\"}"
                    : "{\"data\":[{\"id\":\"claude-a\"},{\"id\":\"claude-b\"}],\"has_more\":false}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            LlmCatalogClient client = new LlmCatalogClient();
            client.mapper = new ObjectMapper();
            AnthropicDiscoveryAdapter adapter = new AnthropicDiscoveryAdapter();
            adapter.catalogClient = client;
            adapter.modelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            assertEquals(List.of("claude-a", "claude-b"), adapter.catalog("test-key"));
            assertEquals(2, pages.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void catalogFailureDoesNotContaminateAnotherProvider() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/openai", exchange -> {
            assertEquals("Bearer openai-key", exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = "{\"data\":[{\"id\":\"gpt-a\"},{\"id\":\"gpt-a\"}]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.createContext("/xai", exchange -> {
            assertEquals("Bearer xai-key", exchange.getRequestHeaders().getFirst("Authorization"));
            byte[] bytes = "{\"unexpected\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            LlmCatalogClient client = new LlmCatalogClient();
            client.mapper = new ObjectMapper();
            OpenAiDiscoveryAdapter openai = new OpenAiDiscoveryAdapter();
            openai.catalogClient = client;
            openai.modelsUrl = base + "/openai";
            XAiDiscoveryAdapter xai = new XAiDiscoveryAdapter();
            xai.catalogClient = client;
            xai.mapper = client.mapper;
            xai.modelsUrl = base + "/xai";
            assertThrows(LlmModelDiscoveryException.class, () -> xai.catalog("xai-key"));
            assertEquals(List.of("gpt-a"), openai.catalog("openai-key"));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void boundedConcurrencyKeepsOrderAndReducesMockedLatency() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        List<String> models = java.util.stream.IntStream.range(0, 8).mapToObj(i -> "model-" + i).toList();
        long serial = runSimulated(models, active, peak, 1);
        assertEquals(1, peak.get());
        peak.set(0);
        long concurrent = runSimulated(models, active, peak, 4);
        assertTrue(peak.get() > 1 && peak.get() <= 4);
        assertTrue(concurrent < serial);
        System.out.printf("Mock discovery: serial=%dms concurrent=%dms calls=%d confirmed=%d peak=%d%n",
                serial, concurrent, models.size(), models.size(), peak.get());
    }

    @Test
    void immediateEmptyCatalogP95IsUnderTwoSecondsWithoutGeneration() {
        LlmDiscoveryAdapter adapter = new LlmDiscoveryAdapter() {
            public LlmProvider provider() { return LlmProvider.GEMINI; }
            public List<String> catalog(String credential) { return List.of(); }
            public ValidationOutcome validate(String model, String credential) { throw new AssertionError(); }
            public boolean isInconclusive(LlmModelDiscoveryException exception) { return false; }
        };
        LlmModelDiscoveryService service = new LlmModelDiscoveryService();
        service.adapters = Map.of(adapter.provider(), adapter);
        List<Long> timings = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            long start = System.nanoTime();
            assertEquals(List.of(), service.discover(LlmProvider.GEMINI, "test-key").models());
            timings.add(Duration.ofNanos(System.nanoTime() - start).toMillis());
        }
        timings.sort(Long::compare);
        long p95 = timings.get(18);
        System.out.printf("Mock empty catalog: p95=%dms calls=20 generation=0%n", p95);
        assertTrue(p95 <= 2000);
    }

    private long runSimulated(List<String> models, AtomicInteger active, AtomicInteger peak, int concurrency) {
        LlmDiscoveryAdapter adapter = new LlmDiscoveryAdapter() {
            public LlmProvider provider() { return LlmProvider.OPENAI; }
            public List<String> catalog(String credential) { return models; }
            public boolean isInconclusive(LlmModelDiscoveryException exception) { return false; }
            public int concurrency() { return concurrency; }
            public ValidationOutcome validate(String model, String credential) {
                int now = active.incrementAndGet();
                peak.accumulateAndGet(now, Math::max);
                try {
                    Thread.sleep(80);
                    return ValidationOutcome.CONFIRMED;
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return ValidationOutcome.INCONCLUSIVE;
                } finally {
                    active.decrementAndGet();
                }
            }
        };
        LlmModelDiscoveryService service = new LlmModelDiscoveryService();
        service.adapters = Map.of(adapter.provider(), adapter);
        long start = System.nanoTime();
        assertEquals(models, service.discover(LlmProvider.OPENAI, "test-key").models());
        return Duration.ofNanos(System.nanoTime() - start).toMillis();
    }
}
