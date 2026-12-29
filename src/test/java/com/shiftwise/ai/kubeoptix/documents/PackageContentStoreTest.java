package com.shiftwise.ai.kubeoptix.documents;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.VersionComponentRequest;

class PackageContentStoreTest {
    @TempDir
    Path root;

    private Path packageDirectory;
    private String uploadId;
    private byte[] content;
    private String manifest;
    private PackageContentStore store;

    @BeforeEach
    void setUp() throws Exception {
        uploadId = UUID.randomUUID().toString();
        content = "# Report".getBytes(StandardCharsets.UTF_8);
        packageDirectory = Files.createDirectories(root.resolve("reports/.document-packages").resolve(UUID.randomUUID().toString()));
        Files.createDirectory(packageDirectory.resolve("components"));
        Files.write(packageDirectory.resolve("components/report.md"), content);
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        manifest = """
                {"schemaVersion":"1.0","uploadId":"%s","components":[
                  {"type":"report","logicalPath":"report.md","mimeType":"text/markdown","size":%d,"sha256":"%s"}
                ]}
                """.formatted(uploadId, content.length, sha256);
        Files.writeString(packageDirectory.resolve("manifest.json"), manifest);
        store = new PackageContentStore();
        store.configurationDirectory = root.resolve("configuration").toString();
        store.objectMapper = new ObjectMapper();
    }

    @Test
    void readsAndVerifiesPackageWithoutModifyingManifest() throws Exception {
        assertArrayEquals(content, store.read(request("report.md")));
        assertEquals(manifest, Files.readString(packageDirectory.resolve("manifest.json")));
    }

    @Test
    void rejectsModifiedContent() throws Exception {
        Files.writeString(packageDirectory.resolve("components/report.md"), "# Replaced");
        DocumentApiException failure = assertThrows(DocumentApiException.class, () -> store.read(request("report.md")));
        assertEquals(422, failure.status());
        assertEquals("CHECKSUM_MISMATCH", failure.code());
    }

    @Test
    void rejectsTraversalAndSymlinks() throws Exception {
        assertEquals(400, assertThrows(DocumentApiException.class,
                () -> store.read(request("../report.md"))).status());
        Path outside = root.resolve("outside.md");
        Files.write(outside, content);
        Files.delete(packageDirectory.resolve("components/report.md"));
        Files.createSymbolicLink(packageDirectory.resolve("components/report.md"), outside);
        assertEquals(503, assertThrows(DocumentApiException.class,
                () -> store.read(request("report.md"))).status());
        assertArrayEquals(content, Files.readAllBytes(outside));
    }

    @Test
    void rejectsMissingOrAmbiguousUploads() throws Exception {
        VersionComponentRequest missing = new VersionComponentRequest(
                "report", "report.md", 0, "text/markdown", null, null, null, "missing", null);
        assertEquals(503, assertThrows(DocumentApiException.class, () -> store.read(missing)).status());
        Path duplicate = Files.createDirectory(packageDirectory.getParent().resolve(UUID.randomUUID().toString()));
        Files.writeString(duplicate.resolve("manifest.json"), manifest);
        Files.createDirectory(duplicate.resolve("components"));
        Files.write(duplicate.resolve("components/report.md"), content);
        assertEquals(503, assertThrows(DocumentApiException.class, () -> store.read(request("report.md"))).status());
    }

    @Test
    void verifiesExistingReportManifestAndPreservesIt() throws Exception {
        Path reports = root.resolve("reports");
        Files.write(reports.resolve("report.md"), content);
        String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        String components = """
                [{"type":"report","path":"report.md","ordinal":0,"mediaType":"text/markdown","sizeBytes":%d,"sha256":"%s"}]"""
                .formatted(content.length, checksum);
        String manifestChecksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(components.getBytes(StandardCharsets.UTF_8)));
        String reportManifest = """
                {"schemaVersion":1,"producer":"analyzer","manifestSha256":"%s","sizeBytes":%d,"components":%s}"""
                .formatted(manifestChecksum, content.length, components);
        Path manifestFile = reports.resolve("report-stem.manifest.json");
        Files.writeString(manifestFile, reportManifest);
        VersionComponentRequest report = new VersionComponentRequest(
                "report", "report.md", 0, "text/markdown", null, null, null, "report-stem", null);
        assertArrayEquals(content, store.read(report));
        assertEquals(reportManifest, Files.readString(manifestFile));
        Files.writeString(manifestFile, reportManifest.replace(checksum, "0".repeat(64)));
        assertEquals("CHECKSUM_MISMATCH", assertThrows(DocumentApiException.class, () -> store.read(report)).code());
    }

    @Test
    void validatesExplicitNamespaceAgainstCollectionManifestsWithoutRewritingThem() throws Exception {
        Path directory = Files.createDirectories(root.resolve("assessment/_collection-metadata/run-123"));
        Path file = directory.resolve("manifest.json");
        String collection = """
                {"schema_version":1,"artifacts":[{"namespace":"team-a","path":"team-a/apps/data.json","producer":"harvester","sha256":"%s"}]}
                """.formatted("a".repeat(64));
        Files.writeString(file, collection);
        store.validateNamespace("{\"namespace\":\"team-a\"}");
        store.validateNamespace("legacy metadata");
        assertEquals(400, assertThrows(DocumentApiException.class,
                () -> store.validateNamespace("{\"namespace\":\"team-b\"}")).status());
        assertEquals(400, assertThrows(DocumentApiException.class,
                () -> store.validateNamespace("{\"namespace\":\"../team-a\"}")).status());
        assertEquals(collection, Files.readString(file));
        Files.writeString(file, collection.replace("team-a/apps/data.json", "team-a/../other"));
        assertEquals(503, assertThrows(DocumentApiException.class,
                () -> store.validateNamespace("{\"namespace\":\"team-a\"}")).status());
    }

    private VersionComponentRequest request(String path) {
        return new VersionComponentRequest("report", path, 0, "text/markdown", null, null, null, uploadId, null);
    }
}
