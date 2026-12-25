package com.shiftwise.ai.kubeoptix.settings;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import javax.sql.DataSource;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class SystemSettingsAnonymizationTest {
    private UUID createdId;

    @Inject
    DataSource dataSource;

    @AfterEach
    void cleanUp() {
        if (createdId != null) {
            QuarkusTransaction.requiringNew().run(() -> SystemSettings.deleteById(createdId));
        }
    }

    @Test
    void persistsUpdatesAndPreservesOmittedOrNullValues() {
        assertEquals(0, SystemSettings.count(), "Test requires an empty settings table");
        String id = put("{}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(true)).extract().path("id");
        createdId = UUID.fromString(id);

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
        assertEquals(0, SystemSettings.count(), "Test requires an empty settings table");
        String id = put("{\"anonymizeApplicationLogs\":null}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(true)).extract().path("id");
        createdId = UUID.fromString(id);
    }

    @Test
    void creationAcceptsFalseAndRejectsNonBoolean() {
        assertEquals(0, SystemSettings.count(), "Test requires an empty settings table");
        put("{\"anonymizeApplicationLogs\":\"false\"}").then().statusCode(400)
                .body("error", equalTo("anonymizeApplicationLogs must be a boolean or null"));
        assertEquals(0, SystemSettings.count());
        String id = put("{\"anonymizeApplicationLogs\":false}").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false)).extract().path("id");
        createdId = UUID.fromString(id);
        given().get("/system-settings").then().statusCode(200)
                .body("anonymizeApplicationLogs", equalTo(false));
    }

    @Test
    void migratesExistingRowsAndPreservesSavedValueAcrossRestart() throws Exception {
        String schema = "anonymization_test_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = dataSource.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("create schema " + schema);
            try {
                sql.execute("create table " + schema + ".system_setings (id uuid primary key, language varchar(255))");
                sql.execute("insert into " + schema + ".system_setings (id, language) values "
                        + "('11111111-1111-1111-1111-111111111111', 'pt-BR')");
                migrate(schema);
                try (ResultSet row = sql.executeQuery(
                        "select language, anonymize_application_logs from " + schema + ".system_setings")) {
                    assertTrue(row.next());
                    assertEquals("pt-BR", row.getString(1));
                    assertTrue(row.getBoolean(2));
                }
                sql.execute("update " + schema + ".system_setings set anonymize_application_logs = false");
                migrate(schema);
                try (ResultSet row = sql.executeQuery(
                        "select language, anonymize_application_logs from " + schema + ".system_setings")) {
                    assertTrue(row.next());
                    assertEquals("pt-BR", row.getString(1));
                    assertFalse(row.getBoolean(2));
                }
            } finally {
                sql.execute("drop table if exists " + schema + ".system_setings");
                sql.execute("drop schema " + schema);
            }
        }
    }

    private void migrate(String schema) {
        StandardServiceRegistry registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.datasource", dataSource)
                .applySetting("hibernate.default_schema", schema)
                .applySetting("hibernate.hbm2ddl.auto", "update")
                .build();
        try (var sessionFactory = new MetadataSources(registry)
                .addAnnotatedClass(SystemSettings.class).buildMetadata().buildSessionFactory()) {
            // Opening the session factory runs Hibernate's schema update.
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }

    private static io.restassured.response.Response put(String body) {
        return given().contentType("application/json").body(body).put("/system-settings");
    }

    private static io.restassured.response.Response patch(String body) {
        return given().contentType("application/json").body(body).patch("/system-settings");
    }
}
