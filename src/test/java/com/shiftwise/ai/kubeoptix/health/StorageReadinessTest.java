package com.shiftwise.ai.kubeoptix.health;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.microprofile.health.HealthCheckResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StorageReadinessTest {

    @TempDir
    Path directory;

    @Test
    void writableDirectoryIsReadyAndProbeIsRemoved() throws IOException {
        ReadinessHealthCheck check = check(directory);

        assertEquals(HealthCheckResponse.Status.UP, check.call().getStatus());
        try (var entries = Files.list(directory)) {
            assertFalse(entries.findAny().isPresent());
        }
    }

    @Test
    void missingOrNonDirectoryStorageIsNotReady() throws IOException {
        assertEquals(HealthCheckResponse.Status.DOWN, check(directory.resolve("missing")).call().getStatus());

        Path file = Files.createFile(directory.resolve("file"));
        assertEquals(HealthCheckResponse.Status.DOWN, check(file).call().getStatus());
    }

    @Test
    void symlinkedStorageIsNotReady() throws IOException {
        Path target = Files.createDirectory(directory.resolve("target"));
        Files.createDirectory(target.resolve("child"));
        Path link = Files.createSymbolicLink(directory.resolve("link"), target);

        assertEquals(HealthCheckResponse.Status.DOWN, check(link).call().getStatus());
        assertEquals(HealthCheckResponse.Status.DOWN, check(link.resolve("child")).call().getStatus());
    }

    @Test
    void pathTraversalIsNotReady() {
        assertEquals(HealthCheckResponse.Status.DOWN, check(directory.resolve("../other")).call().getStatus());
    }

    @Test
    void unwritableStorageIsNotReady() {
        Path readOnlyDirectory = Path.of("/proc");
        assumeTrue(Files.isDirectory(readOnlyDirectory));

        assertEquals(HealthCheckResponse.Status.DOWN, check(readOnlyDirectory).call().getStatus());
    }

    private static ReadinessHealthCheck check(Path path) {
        ReadinessHealthCheck check = new ReadinessHealthCheck();
        check.configurationDirectory = path.toString();
        return check;
    }
}
