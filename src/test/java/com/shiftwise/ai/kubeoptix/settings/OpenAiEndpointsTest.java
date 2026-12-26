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
@TestProfile(OpenAiEndpointsTest.Profile.class)
class OpenAiEndpointsTest {
    private static HttpServer server;
    private static final AtomicInteger catalogCalls = new AtomicInteger();
    private static final AtomicInteger validationCalls = new AtomicInteger();

    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.createContext("/", exchange -> {
                    boolean catalog = exchange.getRequestMethod().equals("GET");
                    (catalog ? catalogCalls : validationCalls).incrementAndGet();
                    boolean authorized = "Bearer test-key".equals(exchange.getRequestHeaders().getFirst("Authorization"));
                    String payload = !authorized ? "{\"error\":\"bad-key private-response\"}"
                            : catalog ? "{\"data\":[{\"id\":\"gpt-test\"}]}"
                            : "{\"choices\":[{\"message\":{\"tool_calls\":[{\"function\":{\"name\":\"availability_probe\"}}]}}]}";
                    byte[] body = payload.getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(authorized ? 200 : 401, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                server.start();
                String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
                return Map.of("kubeoptix.llm.openai.models-url", url,
                        "kubeoptix.llm.openai.chat-completions-url", url);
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
    void discoveryAndConnectionWorkOverHttpAndHideProviderErrors() {
        catalogCalls.set(0);
        validationCalls.set(0);
        given().contentType("application/json")
                .body("{\"provider\":\"openai\",\"credential\":\"test-key\"}")
                .post("/system-settings/llm/models").then().statusCode(200)
                .header("X-LLM-Discovery-Inconclusive", "0").body("[0]", equalTo("gpt-test"));
        assertEquals(1, catalogCalls.get());
        assertEquals(0, validationCalls.get());
        given().contentType("application/json")
                .body("{\"models\":[\"gpt-test\"],\"credential\":\"test-key\"}")
                .post("/system-settings/llm/openai/validate-models").then().statusCode(200)
                .body("models[0]", equalTo("gpt-test")).body("checked", equalTo(1))
                .body("inconclusive", equalTo(0));
        given().contentType("application/json")
                .body("{\"provider\":\"openai\",\"credential\":\"bad-key\"}")
                .post("/system-settings/llm/models").then().statusCode(502)
                .body("error", containsString("credential or permission rejected"))
                .body("error", not(containsString("bad-key")))
                .body("error", not(containsString("private-response")));
        given().contentType("application/json")
                .body("{\"models\":[\"gpt-test\"],\"credential\":\"bad-key\"}")
                .post("/system-settings/llm/openai/validate-models").then().statusCode(502)
                .body("error", containsString("credential or permission rejected"))
                .body("error", not(containsString("bad-key")))
                .body("error", not(containsString("private-response")));
        assertEquals(2, catalogCalls.get());
        assertEquals(2, validationCalls.get());
    }
}
