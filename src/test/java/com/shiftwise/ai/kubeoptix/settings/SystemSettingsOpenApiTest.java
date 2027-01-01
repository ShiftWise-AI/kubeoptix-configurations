package com.shiftwise.ai.kubeoptix.settings;

import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;

@QuarkusTest
@QuarkusTestResource(SystemSettingsOpenApiTest.ModelsProvider.class)
class SystemSettingsOpenApiTest {

    @Inject
    SystemSettingsStore settingsStore;

    @ConfigProperty(name = "kubeoptix.storage.configuration-dir")
    String configurationDirectory;

    public static class ModelsProvider implements QuarkusTestResourceLifecycleManager {
        private HttpServer server;

        @Override
        public Map<String, String> start() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/v1/models", exchange -> {
                    String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                    boolean partial = "Bearer partial-key".equals(authorization);
                    boolean success = "Bearer success-key".equals(authorization) || partial;
                    String error = "Bearer rejected-key".equals(authorization)
                            ? "{\"error\":\"Incorrect API key provided. You can obtain an API key from https://console.x.ai.\"}"
                            : "{\"error\":\"private\"}";
                    byte[] body = (partial ? "{\"data\":[{\"id\":\"grok-bad\"},{\"id\":\"grok-test\"}]}"
                            : success ? "{\"data\":[{\"id\":\"grok-test\"}]}" : error)
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(success ? 200 : 400, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                server.createContext("/v1/chat/completions", exchange -> {
                    if ("Bearer invalid-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                        byte[] body = "{\"error\":\"invalid-key private-response\"}".getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(403, body.length);
                        exchange.getResponseBody().write(body);
                        exchange.close();
                        return;
                    }
                    String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    if (request.contains("\"grok-bad\"")) {
                        exchange.sendResponseHeaders(400, -1);
                        exchange.close();
                        return;
                    }
                    String payload = """
                            {"choices":[{"message":{"role":"assistant","content":"pong"}}]}
                            """;
                    byte[] body = payload.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                server.start();
                String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
                return Map.of("kubeoptix.llm.xai.base-url", baseUrl);
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }

        @Override
        public void stop() {
            if (server != null) {
                server.stop(0);
            }
        }
    }

    @Test
    void openApiContainsSystemSettingsEndpoints() {
        given().accept("application/json")
                .when().get("/q/openapi")
                .then()
                .statusCode(200)
                .body(containsString("/system-settings"))
                .body(containsString("/system-settings/status"))
                .body(containsString("/system-settings/llm/providers"))
                .body(containsString("/system-settings/llm/models"))
                .body(containsString("Discover available LLM models"))
                .body(containsString("/system-settings/runtime/llm"))
                .body(containsString("Settings payload"))
                .body(containsString("azure_openai"))
                .body(containsString("cursor"))
                .body("components.schemas.SystemSettingsRequest.properties.anonymizeApplicationLogs.type", equalTo("boolean"))
                .body("components.schemas.SystemSettingsResponse.properties.anonymizeApplicationLogs.type", equalTo("boolean"));
    }

    @Test
    void discoveryReturnsJsonErrorForUnsupportedProvider() {
        given()
                .contentType("application/json")
                .body("{\"provider\":\"legacy\",\"credential\":\"test-key\"}")
                .when().post("/system-settings/llm/models")
                .then()
                .statusCode(400)
                .contentType("application/json")
                .body("error", equalTo("Unknown LLM provider"));
    }

    @Test
    void cursorDiscoveryIsExplicitlyUnavailable() {
        given()
                .contentType("application/json")
                .body("{\"provider\":\"cursor\",\"credential\":\"test-key\"}")
                .when().post("/system-settings/llm/models")
                .then()
                .statusCode(400)
                .contentType("application/json")
                .body("error", containsString("Cursor model discovery is unavailable"))
                .body("error", containsString("not assumed to be an OpenAI-compatible API"));
    }

    @Test
    void discoveryReturnsModelsAndSafeProviderError() {
        given().contentType("application/json")
                .body("{\"provider\":\"xai\",\"credential\":\"success-key\"}")
                .when().post("/system-settings/llm/models")
                .then().statusCode(200).header("X-LLM-Discovery-Inconclusive", "0")
                .body("[0]", equalTo("grok-test"));

        given().contentType("application/json")
                .body("{\"provider\":\"xai\",\"credential\":\"partial-key\"}")
                .when().post("/system-settings/llm/models")
                .then().statusCode(200).header("X-LLM-Discovery-Inconclusive", "0")
                .body("[0]", equalTo("grok-bad"))
                .body("[1]", equalTo("grok-test"));

        given().contentType("application/json")
                .body("{\"provider\":\"xai\",\"credential\":\"invalid-key\"}")
                .when().post("/system-settings/llm/models")
                .then().statusCode(502).contentType("application/json")
                .body("error", containsString("xai returned HTTP 400"))
                .body("error", not(containsString("invalid-key")))
                .body("error", not(containsString("private")));

        given().contentType("application/json")
                .body("{\"provider\":\"xai\",\"credential\":\"rejected-key\"}")
                .when().post("/system-settings/llm/models")
                .then().statusCode(502).contentType("application/json")
                .body("error", containsString("xAI API key was rejected"))
                .body("error", not(containsString("rejected-key")));
    }

    @Test
    void xaiValidationWorksThroughHttpAndHidesProviderErrors() {
        given().contentType("application/json")
                .body("{\"model\":\"grok-test\",\"credential\":\"success-key\"}")
                .post("/system-settings/llm/xai/validate")
                .then().statusCode(200).body("valid", equalTo(true)).body("inconclusive", equalTo(false));
        given().contentType("application/json")
                .body("{\"model\":\"grok-test\",\"credential\":\"invalid-key\"}")
                .post("/system-settings/llm/xai/validate")
                .then().statusCode(502).body("error", containsString("permission"))
                .body("error", not(containsString("invalid-key")))
                .body("error", not(containsString("private-response")));
    }

    @Test
    void xaiUsesStoredBaseUrlEvenWithAnExplicitCredential() throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/", exchange -> {
            if ("Bearer supplied-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                requests.incrementAndGet();
            }
            String body = exchange.getRequestURI().getPath().endsWith("/models")
                    ? "{\"data\":[{\"id\":\"grok-custom\"}]}"
                    : "{\"choices\":[{\"message\":{\"content\":\"pong\"}}]}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        SystemSettings settings = new SystemSettings();
        settings.llmProvider = LlmProvider.XAI;
        settings.llmBaseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/";
        try {
            settings.id = java.util.UUID.randomUUID();
            settings.createdAt = java.time.LocalDateTime.now();
            settingsStore.update(existing -> new SystemSettingsStore.Update<>(settings, null));
            given().contentType("application/json")
                    .body("{\"provider\":\"xai\",\"credential\":\"supplied-key\"}")
                    .post("/system-settings/llm/models")
                    .then().statusCode(200).body("[0]", equalTo("grok-custom"));
            given().contentType("application/json")
                    .body("{\"model\":\"grok-custom\",\"credential\":\"supplied-key\"}")
                    .post("/system-settings/llm/xai/validate")
                    .then().statusCode(200).body("valid", equalTo(true));
            org.junit.jupiter.api.Assertions.assertEquals(2, requests.get());
        } finally {
            java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(configurationDirectory, "settings.xml"));
            server.stop(0);
        }
    }
}