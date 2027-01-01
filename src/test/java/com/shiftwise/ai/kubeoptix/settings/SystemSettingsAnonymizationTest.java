package com.shiftwise.ai.kubeoptix.settings;

import java.nio.file.Files;
import java.nio.file.Path;

import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

@QuarkusTest
@QuarkusTestResource(SettingsStorageTestResource.class)
class SystemSettingsAnonymizationTest {
    @Inject
    SystemSettingsStore settingsStore;

    @ConfigProperty(name = "kubeoptix.storage.configuration-dir")
    String configurationDirectory;

    @BeforeEach
    @AfterEach
    void cleanUp() throws Exception {
        Files.deleteIfExists(Path.of(configurationDirectory, "settings.xml"));
    }

    @Test
    void persistsUpdatesAndPreservesOmittedOrNullValues() {
        put("{}").then().statusCode(200).body("anonymizeApplicationLogs", equalTo(true));

        patch("{\"anonymizeApplicationLogs\":false}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false));
        given().get("/system-settings").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false));
        patch("{\"language\":\"pt-BR\"}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false));
        patch("{\"anonymizeApplicationLogs\":null}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false));
        put("{}").then().statusCode(200).body("anonymizeApplicationLogs", equalTo(false));
        put("{\"anonymizeApplicationLogs\":null}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false));
        put("{\"anonymizeApplicationLogs\":true}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(true));
        put("{\"anonymizeApplicationLogs\":false}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false));
        patch("{\"anonymizeApplicationLogs\":true}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(true));

        for (String invalid : new String[] { "\"true\"", "1", "0", "[]", "{}" }) {
            String body = "{\"anonymizeApplicationLogs\":" + invalid + "}";
            put(body).then().statusCode(400)
                    .body("error", equalTo("anonymizeApplicationLogs must be a boolean or null"));
            patch(body).then().statusCode(400)
                    .body("error", equalTo("anonymizeApplicationLogs must be a boolean or null"));
        }
        given().get("/system-settings").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(true));
    }

    @Test
    void nullOnCreationDefaultsToTrue() {
        put("{\"anonymizeApplicationLogs\":null}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(true));
    }

    @Test
    void creationAcceptsFalseAndRejectsNonBoolean() {
        put("{\"anonymizeApplicationLogs\":\"false\"}").then().statusCode(400)
                .body("error", equalTo("anonymizeApplicationLogs must be a boolean or null"));
        assertNull(settingsStore.read());
        put("{\"anonymizeApplicationLogs\":false}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false));
        given().get("/system-settings").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false));
    }

    @Test
    void preservesSavedValueAcrossStoreRestart() {
        put("{\"anonymizeApplicationLogs\":false}").then().statusCode(200);
        settingsStore.initialize();
        assertFalse(settingsStore.read().anonymizeApplicationLogs);
    }

    @Test
    void logoSurvivesStoreRestartAndCanBeRemoved() {
        byte[] logo = new byte[] { 1, 2, 3 };
        put("{}").then().statusCode(200);
        given().contentType("application/octet-stream").body(logo)
                .put("/system-settings/logo").then().statusCode(200).body("hasLogo", equalTo(true));
        settingsStore.initialize();
        org.junit.jupiter.api.Assertions.assertArrayEquals(logo,
                given().get("/system-settings/logo").then().statusCode(200).extract().asByteArray());
        given().delete("/system-settings/logo").then().statusCode(204);
        given().get("/system-settings/logo").then().statusCode(404);
    }

    private static io.restassured.response.Response put(String body) {
        return given().contentType("application/json").body(body).put("/system-settings");
    }

    private static io.restassured.response.Response patch(String body) {
        return given().contentType("application/json").body(body).patch("/system-settings");
    }
}
