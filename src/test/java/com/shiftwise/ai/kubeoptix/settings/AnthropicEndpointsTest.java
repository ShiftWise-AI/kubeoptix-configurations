package com.shiftwise.ai.kubeoptix.settings;

import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.AfterAll;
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
import static org.junit.jupiter.api.Assertions.assertEquals;

@QuarkusTest
@TestProfile(AnthropicEndpointsTest.Profile.class)
class AnthropicEndpointsTest {
    private static HttpServer server;
    private static final AtomicInteger status = new AtomicInteger(200);
    private static final AtomicInteger catalogRequests = new AtomicInteger();
    private static final AtomicInteger messageRequests = new AtomicInteger();

    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/", exchange -> {
                    boolean catalog = exchange.getRequestURI().getPath().equals("/models");
                    (catalog ? catalogRequests : messageRequests).incrementAndGet();
                    int responseStatus = "test-key".equals(exchange.getRequestHeaders().getFirst("x-api-key"))
                            && "2023-06-01".equals(exchange.getRequestHeaders().getFirst("anthropic-version"))
                            ? status.get() : 401;
                    String payload = responseStatus != 200 ? "{\"error\":\"private-response test-key\"}"
                            : catalog ? "{\"data\":[{\"id\":\"claude-test\"}],\"has_more\":false}"
                            : "{\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\","
                                    + "\"name\":\"availability_probe\",\"input\":{\"status\":\"ok\"}}]}";
                    byte[] body = payload.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(responseStatus, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                server.start();
                String base = "http://127.0.0.1:" + server.getAddress().getPort();
                return Map.of("kubeoptix.llm.anthropic.models-url", base + "/models",
                        "kubeoptix.llm.anthropic.messages-url", base + "/messages");
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void discoversAndValidatesThroughHttp() {
        status.set(200);
        catalogRequests.set(0);
        messageRequests.set(0);
        given().contentType("application/json")
                .body("{\"provider\":\"anthropic\",\"credential\":\"test-key\"}")
                .post("/system-settings/llm/models").then().statusCode(200)
                .header("X-LLM-Discovery-Inconclusive", "0").body("[0]", equalTo("claude-test"));
        assertEquals(1, catalogRequests.get());
        assertEquals(0, messageRequests.get());
        given().contentType("application/json")
                .body("{\"model\":\"claude-test\",\"credential\":\"test-key\"}")
                .post("/system-settings/llm/anthropic/validate").then().statusCode(200)
                .body("valid", equalTo(true)).body("inconclusive", equalTo(false));
        assertEquals(1, messageRequests.get());
        status.set(403);
        given().contentType("application/json")
                .body("{\"provider\":\"anthropic\",\"credential\":\"test-key\"}")
                .post("/system-settings/llm/models").then().statusCode(502)
                .body("error", containsString("permission"))
                .body("error", not(containsString("test-key")))
                .body("error", not(containsString("private-response")));
        given().contentType("application/json")
                .body("{\"model\":\"claude-test\",\"credential\":\"test-key\"}")
                .post("/system-settings/llm/anthropic/validate").then().statusCode(502)
                .body("error", containsString("permission"))
                .body("error", not(containsString("test-key")))
                .body("error", not(containsString("private-response")));
    }
}
