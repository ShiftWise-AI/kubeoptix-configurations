package com.shiftwise.ai.kubeoptix.documents;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipInputStream;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.Test;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;

@QuarkusTest
class DocumentVersioningEndpointsTest {

    @ConfigProperty(name = "kubeoptix.storage.configuration-dir")
    String configurationDirectory;

    @Test
    void publishesOnlyExplicitNamespacesFoundInCollectionManifests() throws Exception {
        Path run = Files.createDirectories(Path.of(configurationDirectory).getParent()
                .resolve("assessment/_collection-metadata/run-" + UUID.randomUUID()));
        Path manifest = run.resolve("manifest.json");
        String collection = """
                {"schema_version":1,"artifacts":[{"namespace":"team-a","path":"team-a/apps/data.json","producer":"harvester","sha256":"%s"}]}
                """.formatted("a".repeat(64));
        Files.writeString(manifest, collection);
        String documentId = createDocument("namespace-" + UUID.randomUUID());
        String body = """
                {"description":"Namespace publication","metadata":%s,"components":[{
                  "type":"report","path":"report.md","mediaType":"text/markdown","content":"# Report",
                  "metadata":"{\\"namespace\\":\\"%%s\\"}"
                }]}
                """.formatted(metadata());
        given().contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", UUID.randomUUID().toString())
                .body(body.formatted("unknown")).post("/documents/{id}/versions", documentId)
                .then().statusCode(400).body("code", equalTo("INVALID_MANIFEST"));
        given().contentType(MediaType.APPLICATION_JSON).header("Idempotency-Key", UUID.randomUUID().toString())
                .body(body.formatted("team-a")).post("/documents/{id}/versions", documentId)
                .then().statusCode(201).body("components[0].metadata", equalTo("{\"namespace\":\"team-a\"}"));
        org.junit.jupiter.api.Assertions.assertEquals(collection, Files.readString(manifest));
    }

    @Test
    void publishesImmutableSnapshotFromExistingPackageManifest() throws Exception {
        String uploadId = UUID.randomUUID().toString();
        Path packageDirectory = Files.createDirectories(Path.of(configurationDirectory).getParent()
                .resolve("reports/.document-packages").resolve(UUID.randomUUID().toString()));
        Path componentDirectory = Files.createDirectory(packageDirectory.resolve("components"));
        byte[] report = "# Package report".getBytes(StandardCharsets.UTF_8);
        Path reportFile = componentDirectory.resolve("report.md");
        Files.write(reportFile, report);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(report));
        String manifest = """
                {"schemaVersion":"1.0","uploadId":"%s","components":[
                  {"type":"report","logicalPath":"report.md","mimeType":"text/markdown","size":%d,"sha256":"%s"}
                ]}
                """.formatted(uploadId, report.length, checksum);
        Path manifestFile = packageDirectory.resolve("manifest.json");
        Files.writeString(manifestFile, manifest);

        String documentId = createDocument("package-" + UUID.randomUUID());
        String body = """
                {"description":"Package publication","metadata":%s,"components":[{
                  "type":"report","path":"report.md","mediaType":"text/markdown","uploadId":"%s"
                }]}
                """.formatted(metadata(), uploadId);
        String versionId = given().contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", UUID.randomUUID().toString()).body(body)
                .post("/documents/{id}/versions", documentId).then().statusCode(201).extract().path("id");
        Files.writeString(reportFile, "# Modified");
        byte[] archive = given().get("/documents/{id}/versions/{versionId}/archive", documentId, versionId)
                .then().statusCode(200).extract().asByteArray();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(archive))) {
            org.junit.jupiter.api.Assertions.assertEquals("report.md", zip.getNextEntry().getName());
            org.junit.jupiter.api.Assertions.assertArrayEquals(report, zip.readAllBytes());
        }
        org.junit.jupiter.api.Assertions.assertEquals(manifest, Files.readString(manifestFile));
        given().contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .body(body.replace("\"description\"", "\"expectedCurrentVersionId\":\"" + versionId + "\",\"description\""))
                .post("/documents/{id}/versions", documentId).then().statusCode(422)
                .body("code", equalTo("CHECKSUM_MISMATCH"));
    }

    @Test
    void acceptsDashboardDraftPayloadAndReturnsItInDocumentResponses() {
        String authorId = createPerson("/authors", "Draft Author");
        String customerId = createPerson("/costumers-list", "Draft Customer");
        String alias = "dashboard-draft-" + UUID.randomUUID();

        String documentId = given()
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {
                          "alias": "%s",
                          "draft": {
                            "metadata": {
                              "title": "Dashboard report",
                              "description": "Dashboard draft",
                              "projectManager": "Manager",
                              "costumer": "Customer",
                              "authorIds": ["%s"],
                              "costumersListIds": ["%s"]
                            },
                            "components": [
                              {
                                "kind": "report",
                                "logicalPath": "report.md",
                                "ordinal": 0,
                                "content": "# Report",
                                "mimeType": "text/markdown"
                              },
                              {
                                "kind": "appendix",
                                "logicalPath": "appendix.md",
                                "ordinal": 0
                              }
                            ]
                          }
                        }
                        """.formatted(alias, authorId, customerId))
                .when().post("/documents")
                .then().statusCode(201)
                .body("alias", equalTo(alias))
                .body("draft.draft.metadata.title", equalTo("Dashboard report"))
                .body("draft.components", hasSize(2))
                .extract().path("id");

        given()
                .when().get("/documents")
                .then().statusCode(200)
                .body("find { it.alias == '%s' }.draft.components".formatted(alias), hasSize(2));

        given()
                .when().get("/documents/{id}", documentId)
                .then().statusCode(200)
                .body("draft.draft.description", equalTo("Dashboard draft"));

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "publish-" + UUID.randomUUID())
                .body("""
                        {"expectedCurrentVersionId": null}
                        """)
                .when().post("/documents/{id}/versions", documentId)
                .then().statusCode(201)
                .body("components", hasSize(1))
                .body("components[0].type", equalTo("report"));
    }

    @Test
    void publishesRestoresAndExportsImmutableVersions() {
        String name = "versioned-" + UUID.randomUUID();
        String documentId = given()
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {
                          "name": "%s",
                          "metadata": {
                            "title": "Versioned report",
                            "description": "Initial description",
                            "projectManager": "Manager",
                            "customer": {"displayName": "Customer", "referenceIds": []},
                            "authors": [{
                              "name": "Author",
                              "position": "Engineer",
                              "email": "author@example.test"
                            }],
                            "locale": "en-US",
                            "status": "draft"
                          }
                        }
                        """.formatted(name))
                .when().post("/documents")
                .then().statusCode(201)
                .header(HttpHeaders.LOCATION, containsString("/documents/"))
                .extract().path("id");

        given()
                .when().get("/documents/by-name/{name}", name)
                .then().statusCode(200)
                .body("id", equalTo(documentId));

        String draftEtag = given()
                .contentType(MediaType.APPLICATION_JSON)
                .body(draftBody("Draft report"))
                .when().put("/documents/{id}/draft", documentId)
                .then().statusCode(200)
                .header(HttpHeaders.ETAG, notNullValue())
                .extract().header(HttpHeaders.ETAG);

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.IF_MATCH, draftEtag)
                .body(draftBody("Updated draft report"))
                .when().put("/documents/{id}/draft", documentId)
                .then().statusCode(200);

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.IF_MATCH, draftEtag)
                .body(draftBody("Stale draft report"))
                .when().put("/documents/{id}/draft", documentId)
                .then().statusCode(412)
                .body("code", equalTo("DRAFT_CHANGED"));

        String firstVersionId = given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "publish-" + UUID.randomUUID())
                .body(publishBody("Initial publication", "Initial report", null))
                .when().post("/documents/{id}/versions", documentId)
                .then().statusCode(201)
                .body("sequence", equalTo(1))
                .body("completenessStatus", equalTo("complete"))
                .extract().path("id");

        given()
                .when().get("/documents/{id}/versions/{versionId}/manifest", documentId, firstVersionId)
                .then().statusCode(200)
                .body("components", hasSize(1))
                .body("manifestSha256.length()", equalTo(64));

        String key = "repeat-" + UUID.randomUUID();
        String publishBody = publishBody("Second publication", "Second report", firstVersionId);
        String secondVersionId = given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key)
                .body(publishBody)
                .when().post("/documents/{id}/versions", documentId)
                .then().statusCode(201)
                .body("sequence", equalTo(2))
                .extract().path("id");

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key)
                .body(publishBody)
                .when().post("/documents/{id}/versions", documentId)
                .then().statusCode(201)
                .body("id", equalTo(secondVersionId));

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key)
                .body(publishBody("Divergent retry", "Divergent report", secondVersionId))
                .when().post("/documents/{id}/versions", documentId)
                .then().statusCode(409)
                .body("code", equalTo("IDEMPOTENCY_CONFLICT"));

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", key + "-conflict")
                .body(publishBody("Conflict", "Conflict report", firstVersionId))
                .when().post("/documents/{id}/versions", documentId)
                .then().statusCode(409)
                .body("code", equalTo("VERSION_CONFLICT"));

        String restoredVersionId = given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "restore-" + UUID.randomUUID())
                .body("""
                        {
                          "expectedCurrentVersionId": "%s",
                          "description": "Rollback",
                          "replaceDraft": false
                        }
                        """.formatted(secondVersionId))
                .when().post("/documents/{id}/versions/{versionId}/restore", documentId, firstVersionId)
                .then().statusCode(201)
                .body("sequence", equalTo(3))
                .body("restoredFromVersionId", equalTo(firstVersionId))
                .extract().path("id");

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"otherVersionId": "%s"}
                        """.formatted(secondVersionId))
                .when().post("/documents/{id}/versions/{versionId}/compare", documentId, restoredVersionId)
                .then().statusCode(200)
                .body("manifestEqual", equalTo(false));

        given()
                .when().get("/documents/{id}/versions/{versionId}/archive", documentId, restoredVersionId)
                .then().statusCode(200)
                .contentType(equalTo("application/zip"));

        given()
                .when().get("/documents/{id}/versions/{versionId}/pdf", documentId, restoredVersionId)
                .then().statusCode(200)
                .contentType(equalTo("application/pdf"));

        given()
                .when().delete("/documents/{id}", documentId)
                .then().statusCode(204);

        given()
                .when().get("/documents/{id}", documentId)
                .then().statusCode(404)
                .body("code", equalTo("DOCUMENT_NOT_FOUND"));

        given()
                .when().get("/documents/{id}/versions/{versionId}", documentId, restoredVersionId)
                .then().statusCode(200)
                .body("id", equalTo(restoredVersionId));
    }

    @Test
    void rejectsChecksumAndDuplicateManifestPaths() {
        String documentId = createDocument("manifest-" + UUID.randomUUID());

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "bad-checksum-" + UUID.randomUUID())
                .body("""
                        {
                          "description": "Invalid",
                          "metadata": %s,
                          "components": [{
                            "type": "report",
                            "path": "report.md",
                            "mediaType": "text/markdown",
                            "content": "report",
                            "sha256": "0000000000000000000000000000000000000000000000000000000000000000"
                          }]
                        }

                        """.formatted(metadata()))
                .when().post("/documents/{id}/versions", documentId)
                .then().statusCode(422)
                .body("code", equalTo("CHECKSUM_MISMATCH"));

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "duplicate-path-" + UUID.randomUUID())
                .body("""
                        {
                          "description": "Invalid",
                          "metadata": %s,
                          "components": [
                            {"type": "report", "path": "same.md", "mediaType": "text/markdown", "content": "a"},
                            {"type": "appendix", "path": "same.md", "mediaType": "text/markdown", "content": "b"}
                          ]
                        }
                        """.formatted(metadata()))
                .when().post("/documents/{id}/versions", documentId)
                .then().statusCode(400)
                .body("code", equalTo("INVALID_MANIFEST"));

        given()
                .when().get("/documents/{id}/versions", documentId)
                .then().statusCode(200)
                .body("$", hasSize(0));
    }

    @Test
    void permanentlyDeletesVersionsDraftsAndAllowsRecreation() throws Exception {
        String name = "permanent-" + UUID.randomUUID();
        String marker = "report-" + UUID.randomUUID();
        String documentId = createDocument(name);
        String otherId = createDocument("untouched-" + UUID.randomUUID());
        String versionId = given().contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .body(publishBody("Publication", marker, null))
                .post("/documents/{id}/versions", documentId)
                .then().statusCode(201).extract().path("id");
        given().contentType(MediaType.APPLICATION_JSON)
                .body(draftBody(marker + "-draft"))
                .put("/documents/{id}/draft", documentId)
                .then().statusCode(200);

        given().delete("/documents/{id}/permanent", documentId).then().statusCode(204);
        given().get("/documents/{id}", documentId).then().statusCode(404);
        given().get("/documents/{id}/versions/{versionId}", documentId, versionId).then().statusCode(404);
        given().get("/documents/{id}", otherId).then().statusCode(200);
        String persisted = Files.readString(Path.of(configurationDirectory).resolve("documents.json"));
        org.junit.jupiter.api.Assertions.assertFalse(persisted.contains(documentId));
        org.junit.jupiter.api.Assertions.assertFalse(persisted.contains(versionId));
        org.junit.jupiter.api.Assertions.assertFalse(persisted.contains(marker));
        createDocument(name);
    }

    @Test
    void permanentlyDeletesPreviouslyArchivedDocumentsAndLegacyVersions() {
        String documentId = createDocument("archived-" + UUID.randomUUID());
        given().delete("/documents/{id}", documentId).then().statusCode(204);
        given().delete("/documents/{id}/permanent", documentId).then().statusCode(204);

        String authorId = createPerson("/authors", "Author");
        String customerId = createPerson("/costumers-list", "Customer");
        String name = "legacy-delete-" + UUID.randomUUID() + "::" + authorId + "::" + customerId;
        createLegacyDocument(name, authorId, customerId);
        String versionId = createLegacyVersion(name, "Legacy report");
        given().delete("/documents/{name}/permanent", name).then().statusCode(204);
        given().get("/documents/{name}", name).then().statusCode(404);
        given().get("/versions/{id}", versionId).then().statusCode(404);
    }

    @Test
    void consolidatesEquivalentLegacyCombinationsWithoutRewritingLegacyRows() {
        String baseName = "legacy-" + UUID.randomUUID();
        String firstAuthor = createPerson("/authors", "Author One");
        String secondAuthor = createPerson("/authors", "Author Two");
        String firstCustomer = createPerson("/costumers-list", "Customer One");
        String secondCustomer = createPerson("/costumers-list", "Customer Two");
        String firstName = baseName + "::" + firstAuthor + "::" + firstCustomer;
        String secondName = baseName + "::" + secondAuthor + "::" + secondCustomer;

        createLegacyDocument(firstName, firstAuthor, firstCustomer);
        createLegacyDocument(secondName, secondAuthor, secondCustomer);
        String legacyVersionId = createLegacyVersion(firstName, "Shared report");
        createLegacyVersion(secondName, "Shared report");

        given()
                .header("X-Kubeoptix-Actor", "migration-test")
                .when().post("/documents/legacy-migration")
                .then().statusCode(200)
                .body("documentsMigrated", equalTo(1))
                .body("versionsMigrated", equalTo(1))
                .body("conflicts", equalTo(0));

        String documentId = given()
                .when().get("/documents/by-name/{name}", baseName)
                .then().statusCode(200)
                .body("currentVersionId", notNullValue())
                .extract().path("id");

        given()
                .when().get("/documents/{id}", documentId)
                .then().statusCode(200);

        given()
                .when().get("/documents/{name}", firstName)
                .then().statusCode(200)
                .body("documentName", equalTo(firstName));

        given()
                .when().post("/documents/legacy-migration")
                .then().statusCode(200)
                .body("documentsMigrated", equalTo(0))
                .body("skipped", equalTo(1));

        given()
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {
                          "versionNumber": "9.9",
                          "description": "Changed",
                          "markdownContent": "Changed",
                          "documentName": "%s"
                        }
                        """.formatted(firstName))
                .when().put("/versions/{id}", legacyVersionId)
                .then().statusCode(405)
                .body("code", equalTo("VERSION_IMMUTABLE"));

        given()
                .when().delete("/versions/{id}", legacyVersionId)
                .then().statusCode(405)
                .body("code", equalTo("VERSION_IMMUTABLE"));

        given()
                .when().delete("/documents/{name}", firstName)
                .then().statusCode(204);

        given()
                .when().get("/versions/{id}", legacyVersionId)
                .then().statusCode(200);

        given().delete("/documents/{id}/permanent", documentId).then().statusCode(204);
        given().get("/documents/{name}", firstName).then().statusCode(404);
        given().get("/documents/{name}", secondName).then().statusCode(404);
        given().get("/versions/{id}", legacyVersionId).then().statusCode(404);
    }

    @Test
    void serializesConcurrentPublicationsAgainstTheSameExpectedVersion() throws Exception {
        String documentId = createDocument("concurrent-" + UUID.randomUUID());
        CountDownLatch ready = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> publishConcurrently(
                    ready, documentId, publishBody("Concurrent one", "One", null)));
            var second = executor.submit(() -> publishConcurrently(
                    ready, documentId, publishBody("Concurrent two", "Two", null)));
            ready.countDown();
            int firstStatus = first.get(20, TimeUnit.SECONDS);
            int secondStatus = second.get(20, TimeUnit.SECONDS);
            org.junit.jupiter.api.Assertions.assertEquals(
                    java.util.Set.of(201, 409), java.util.Set.of(firstStatus, secondStatus));
        } finally {
            executor.shutdownNow();
        }

        given()
                .when().get("/documents/{id}/versions", documentId)
                .then().statusCode(200)
                .body("$", hasSize(1));
    }

    private static String createDocument(String name) {
        return given()
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"name":"%s","metadata":%s}
                        """.formatted(name, metadata()))
                .when().post("/documents")
                .then().statusCode(201)
                .extract().path("id");
    }

    private static String draftBody(String report) {
        return """
                {
                  "description": "Draft",
                  "metadata": %s,
                  "components": [{
                    "type": "report",
                    "path": "report.md",
                    "mediaType": "text/markdown",
                    "content": %s
                  }]
                }
                """.formatted(metadata(), '"' + report + '"');
    }

    private static String publishBody(String description, String report, String expectedVersionId) {
        String expected = expectedVersionId == null
                ? ""
                : "\"expectedCurrentVersionId\":\"" + expectedVersionId + "\",";
        return """
                {
                  %s
                  "description": "%s",
                  "metadata": %s,
                  "components": [{
                    "type": "report",
                    "path": "report.md",
                    "mediaType": "text/markdown",
                    "content": "%s"
                  }]
                }
                """.formatted(expected, description, metadata(), report);
    }

    private static String metadata() {
        return """
                {
                  "title": "Versioned report",
                  "description": "Document description",
                  "projectManager": "Manager",
                  "customer": {"displayName": "Customer", "referenceIds": []},
                  "authors": [{
                    "name": "Author",
                    "position": "Engineer",
                    "email": "author@example.test"
                  }],
                  "locale": "en-US",
                  "status": "published"
                }
                """;
    }

    private static String createPerson(String path, String name) {
        return given()
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {"name":"%s","position":"Engineer","email":"%s@example.test"}
                        """.formatted(name, UUID.randomUUID()))
                .when().post(path)
                .then().statusCode(201)
                .extract().path("id");
    }

    private static void createLegacyDocument(String name, String authorId, String customerId) {
        given()
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {
                          "documentName": "%s",
                          "title": "Legacy report",
                          "projectManager": "Manager",
                          "costumer": "Customer",
                          "authorId": "%s",
                          "costumersListId": "%s"
                        }
                        """.formatted(name, authorId, customerId))
                .when().post("/documents")
                .then().statusCode(201);
    }

    private static String createLegacyVersion(String name, String content) {
        return given()
                .contentType(MediaType.APPLICATION_JSON)
                .body("""
                        {
                          "versionNumber": "0.1",
                          "description": "Legacy publication",
                          "markdownContent": "%s",
                          "documentName": "%s"
                        }
                        """.formatted(content, name))
                .when().post("/versions")
                .then().statusCode(201)
                .extract().path("id");
    }

    private static int publishConcurrently(
            CountDownLatch ready, String documentId, String body) throws InterruptedException {
        ready.await();
        return given()
                .contentType(MediaType.APPLICATION_JSON)
                .header("Idempotency-Key", "concurrent-" + UUID.randomUUID())
                .body(body)
                .when().post("/documents/{id}/versions", documentId)
                .thenReturn()
                .statusCode();
    }

}
