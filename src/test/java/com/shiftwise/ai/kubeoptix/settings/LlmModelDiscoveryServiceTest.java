package com.shiftwise.ai.kubeoptix.settings;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
            service.cursorSdkService = new CursorSdkService();
            service.cursorSdkService.objectMapper = new ObjectMapper();
            service.cursorSdkService.sdkExecutable = "/bin/false";
            service.cursorSdkService.sdkHelper = "unused";
            service.cursorSdkService.timeoutSeconds = 5;
            service.openAiModelsUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/models";
            service.xAiModelsUrl = service.openAiModelsUrl;

            assertEquals(List.of("gpt-4.1"), service.discover(LlmProvider.OPENAI, "test-key"));

            body.set("");
            assertEquals(List.of(), service.discover(LlmProvider.OPENAI, "test-key"));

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
            assertEquals(502, exception.statusCode());
            assertTrue(exception.getMessage().contains("Cursor SDK"));
        } finally {
            server.stop(0);
        }
    }
}
