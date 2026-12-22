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
                    boolean success = "Bearer success-key".equals(authorization);
                    String error = "Bearer rejected-key".equals(authorization)
                            ? "{\"error\":\"Incorrect API key provided. You can obtain an API key from https://console.x.ai.\"}"
                            : "{\"error\":\"private\"}";
                    byte[] body = (success ? "{\"data\":[{\"id\":\"grok-test\"}]}" : error)
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(success ? 200 : 400, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                server.createContext("/api/v1/exports/enterprise-ai-usage", exchange -> {
                    String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                    boolean valid = "Bearer air-valid".equals(authorization);
                    int status = valid ? 200
                            : "Bearer air-forbidden".equals(authorization) ? 403
                                    : "Bearer air-limited".equals(authorization) ? 429 : 401;
                    byte[] body = "{\"data\":[{\"cost_center\":\"730\"}]}".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(status, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                server.start();
                String origin = "http://127.0.0.1:" + server.getAddress().getPort();
                return Map.of(
                        "kubeoptix.llm.xai.models-url", origin + "/models",
                        "kubeoptix.air.base-url", origin);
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
        given()
                .when().get("/q/openapi")
                .then()
                .statusCode(200)
                .body(containsString("/system-settings"))
                .body(containsString("/system-settings/status"))
                .body(containsString("/system-settings/llm/providers"))
                .body(containsString("/system-settings/llm/models"))
                .body(containsString("Discover available LLM models"))
                .body(containsString("/system-settings/runtime/llm"))
                .body(containsString("/system-settings/air-api/validate"))
                .body(containsString("Settings payload"))
                .body(containsString("azure_openai"));
    }

    @Test
    void airValidationDiscardsDataAndReturnsOnlyAuthenticationStatus() {
        given().contentType("application/json")
                .body("{\"credential\":\"air-valid\"}")
                .when().post("/system-settings/air-api/validate")
                .then().statusCode(200)
                .body("status", equalTo("authenticated"))
                .body("upstreamStatus", org.hamcrest.Matchers.nullValue())
                .body("$", not(containsString("cost_center")));

        given().contentType("application/json")
                .body("{\"credential\":\"air-invalid\"}")
                .when().post("/system-settings/air-api/validate")
                .then().statusCode(200)
                .body("status", equalTo("unauthorized"));

        given().contentType("application/json")
                .body("{\"credential\":\"air-forbidden\"}")
                .when().post("/system-settings/air-api/validate")
                .then().statusCode(200)
                .body("status", equalTo("forbidden"));

        given().contentType("application/json")
                .body("{\"credential\":\"air-limited\"}")
                .when().post("/system-settings/air-api/validate")
                .then().statusCode(200)
                .body("status", equalTo("upstream_error"))
                .body("upstreamStatus", equalTo(429));
    }

    @Test
    void airCredentialIsPersistedAndOnlyItsMaskedStatusIsReturned() {
        given().contentType("application/json")
                .body("{\"airApiKey\":\"air-secret-test\",\"airApiCredentialAction\":\"set\"}")
                .when().put("/system-settings")
                .then().statusCode(200)
                .body("airApiCredential.configured", equalTo(true))
                .body("airApiCredential.masked", equalTo("********"))
                .body("$", not(containsString("air-secret-test")));

        given().when().get("/system-settings")
                .then().statusCode(200)
                .body("airApiCredential.configured", equalTo(true))
                .body("$", not(containsString("air-secret-test")));

        given().contentType("application/json")
                .body("{}")
                .when().post("/system-settings/air-api/validate")
                .then().statusCode(200)
                .body("status", equalTo("unauthorized"));

        given().contentType("application/json")
                .body("{\"credential\":\"\"}")
                .when().post("/system-settings/air-api/validate")
                .then().statusCode(400);

        given().contentType("application/json")
                .body("{\"airApiCredentialAction\":\"clear\"}")
                .when().patch("/system-settings")
                .then().statusCode(200)
                .body("airApiCredential.configured", equalTo(false))
                .body("airApiCredential.masked", org.hamcrest.Matchers.nullValue());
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
    void discoveryReturnsModelsAndSafeProviderError() {
        given().contentType("application/json")
                .body("{\"provider\":\"xai\",\"credential\":\"success-key\"}")
                .when().post("/system-settings/llm/models")
                .then().statusCode(200).body("[0]", equalTo("grok-test"));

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
}