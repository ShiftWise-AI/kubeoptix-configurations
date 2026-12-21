package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
        server.start();

        try {
            LlmModelDiscoveryService service = new LlmModelDiscoveryService();
            service.objectMapper = new ObjectMapper();
            service.openAiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";

            assertEquals(List.of("gpt-4.1"), service.discover(LlmProvider.OPENAI, "test-key"));

            body.set("");
            assertEquals(List.of(), service.discover(LlmProvider.OPENAI, "test-key"));

            status.set(401);
            body.set("{\"error\":\"unauthorized\"}");
            LlmModelDiscoveryException exception = assertThrows(LlmModelDiscoveryException.class,
                    () -> service.discover(LlmProvider.OPENAI, "test-key"));
            assertEquals(502, exception.statusCode());
        } finally {
            server.stop(0);
        }
    }
}
