package com.shiftwise.ai.kubeoptix.settings;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Comparator;
import java.util.Map;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;

public class SettingsStorageTestResource implements QuarkusTestResourceLifecycleManager {
    private Path root;

    @Override
    public Map<String, String> start() {
        try {
            root = Files.createTempDirectory("kubeoptix-settings-test-");
            Path data = Files.createDirectory(root.resolve("data"));
            Path key = root.resolve("settings-key");
            byte[] randomKey = new byte[32];
            new SecureRandom().nextBytes(randomKey);
            Files.writeString(key, Base64.getEncoder().encodeToString(randomKey));
            return Map.of(
                    "kubeoptix.storage.configuration-dir", data.resolve("configuration").toString(),
                    "kubeoptix.settings.key-file", key.toString());
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    @Override
    public void stop() {
        if (root == null) {
            return;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
