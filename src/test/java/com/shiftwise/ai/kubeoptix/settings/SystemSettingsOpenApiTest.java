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
                    boolean success = "Bearer success-key".equals(exchange.getRequestHeaders().getFirst("Authorization"));
                    byte[] body = (success ? "{\"data\":[{\"id\":\"grok-test\"}]}" : "{\"error\":\"private\"}")
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(success ? 200 : 400, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                server.start();
                return Map.of("kubeoptix.llm.xai.models-url",
                        "http://127.0.0.1:" + server.getAddress().getPort() + "/models");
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
                .body(containsString("Settings payload"));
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
    }
}