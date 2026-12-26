package com.shiftwise.ai.kubeoptix.settings;

import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;

@QuarkusTest
@QuarkusTestResource(SystemSettingsOpenApiTest.ModelsProvider.class)
class SystemSettingsOpenApiTest {

    public static class ModelsProvider implements QuarkusTestResourceLifecycleManager {
        private HttpServer server;

        @Override
        public Map<String, String> start() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/models", exchange -> {
                    String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                    boolean partial = "Bearer partial-key".equals(authorization);
                    boolean success = "Bearer success-key".equals(authorization) || partial
                            || "Bearer unconfirmed-key".equals(authorization);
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
                server.createContext("/responses", exchange -> {
                    String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    if ("Bearer unconfirmed-key".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                        byte[] body = "{\"status\":\"completed\",\"output\":[]}".getBytes(StandardCharsets.UTF_8);
                        exchange.sendResponseHeaders(200, body.length);
                        exchange.getResponseBody().write(body);
                        exchange.close();
                        return;
                    }
                    if (request.contains("\"grok-bad\"")) {
                        exchange.sendResponseHeaders(400, -1);
                        exchange.close();
                        return;
                    }
                    String payload = """
                            {"status":"completed","output":[{"type":"function_call","name":"availability_probe"}]}
                            """;
                    byte[] body = payload.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                server.start();
                String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
                return Map.of(
                        "kubeoptix.llm.xai.models-url", baseUrl + "/models",
                        "kubeoptix.llm.xai.responses-url", baseUrl + "/responses");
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
                .body(containsString("/system-settings/llm/models/details"))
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
                .then().statusCode(200).header("X-LLM-Discovery-Inconclusive", "1")
                .body("[0]", equalTo("grok-test"));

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
                .body("category", equalTo("authentication"))
                .body("providerStatus", equalTo(400))
                .body("error", not(containsString("rejected-key")));
    }

    @Test
    void detailedDiscoveryReturnsCountsWithoutChangingLegacyContract() {
        given().contentType("application/json")
                .body("{\"provider\":\"xai\",\"credential\":\"partial-key\"}")
                .when().post("/system-settings/llm/models/details")
                .then().statusCode(200)
                .body("provider", equalTo("xai"))
                .body("models[0]", equalTo("grok-test"))
                .body("checked", equalTo(2))
                .body("inconclusive", equalTo(1))
                .body("notStarted", equalTo(0))
                .body("state", equalTo("partial"))
                .body("reason", equalTo("inconclusive_checks"));

        given().contentType("application/json")
                .body("{\"provider\":\"xai\",\"credential\":\"unconfirmed-key\"}")
                .when().post("/system-settings/llm/models/details")
                .then().statusCode(200)
                .body("models.size()", equalTo(0))
                .body("checked", equalTo(1))
                .body("inconclusive", equalTo(1))
                .body("state", equalTo("unconfirmed"))
                .body("reason", equalTo("no_confirmation"));
    }
}