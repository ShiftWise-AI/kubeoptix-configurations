package com.shiftwise.ai.kubeoptix.settings;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SystemSettingsStoreTest {
    @TempDir
    Path root;

    private Path data;
    private Path key;
    private SystemSettingsStore store;

    @BeforeEach
    void setUp() throws Exception {
        data = Files.createDirectory(root.resolve("data"));
        key = root.resolve("key");
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        Files.writeString(key, Base64.getEncoder().encodeToString(keyBytes));
        store = newStore();
    }

    @Test
    void encryptsCredentialsAndPersistsSettingsAndLogoAcrossRestart() throws Exception {
        SystemSettings settings = settings();
        settings.cursorApiKey = "cursor-test-credential";
        settings.llmApiKey = "llm-test-credential";
        settings.logo = new byte[] { 1, 2, 3 };
        store.update(current -> new SystemSettingsStore.Update<>(settings, null));

        String xml = Files.readString(data.resolve("configuration/settings.xml"));
        assertTrue(xml.contains("schemaVersion"));
        assertFalse(xml.contains(settings.cursorApiKey));
        assertFalse(xml.contains(settings.llmApiKey));
        SystemSettings restored = newStore().read();
        assertEquals(settings.id, restored.id);
        assertEquals(settings.createdAt, restored.createdAt);
        assertEquals(settings.cursorApiKey, restored.cursorApiKey);
        assertEquals(settings.llmApiKey, restored.llmApiKey);
        assertArrayEquals(settings.logo, restored.logo);
    }

    @Test
    void serializesConcurrentReadModifyWriteOperations() throws Exception {
        SystemSettings settings = settings();
        settings.cursorModel = "0";
        store.update(current -> new SystemSettingsStore.Update<>(settings, null));
        SystemSettingsStore secondStore = newStore();
        try (var executor = Executors.newFixedThreadPool(8)) {
            var tasks = java.util.stream.IntStream.range(0, 40)
                    .<java.util.concurrent.Callable<Void>>mapToObj(index -> () -> {
                        SystemSettingsStore selected = index % 2 == 0 ? store : secondStore;
                        selected.update(current -> {
                            current.cursorModel = Integer.toString(Integer.parseInt(current.cursorModel) + 1);
                            return new SystemSettingsStore.Update<>(current, null);
                        });
                        return null;
                    }).toList();
            for (var result : executor.invokeAll(tasks)) {
                result.get(10, TimeUnit.SECONDS);
            }
        }
        assertEquals("40", store.read().cursorModel);
    }

    @Test
    void rejectsSymlinkedSettingsAndDoesNotTouchTarget() throws Exception {
        Path target = root.resolve("target");
        Files.writeString(target, "untouched");
        Files.createSymbolicLink(data.resolve("configuration/settings.xml"), target);

        assertThrows(IllegalStateException.class, store::read);
        assertThrows(IllegalStateException.class,
                () -> store.update(current -> new SystemSettingsStore.Update<>(settings(), null)));
        assertEquals("untouched", Files.readString(target));
    }

    @Test
    void rejectsMissingOrInvalidEncryptionKey() throws Exception {
        Files.writeString(key, "not-a-key");
        assertThrows(IllegalStateException.class, this::newStore);
        Files.delete(key);
        assertThrows(IllegalStateException.class, this::newStore);
    }

    @Test
    void rejectsWrongKeyForExistingCredentials() throws Exception {
        SystemSettings settings = settings();
        settings.llmApiKey = "test-credential";
        store.update(current -> new SystemSettingsStore.Update<>(settings, null));
        byte[] wrongKey = new byte[32];
        new SecureRandom().nextBytes(wrongKey);
        Files.writeString(key, Base64.getEncoder().encodeToString(wrongKey));
        assertThrows(IllegalStateException.class, this::newStore);
    }

    @Test
    void failedUpdateDoesNotPublishChanges() {
        SystemSettings settings = settings();
        settings.cursorModel = "before";
        store.update(current -> new SystemSettingsStore.Update<>(settings, null));
        assertThrows(IllegalArgumentException.class, () -> store.update(current -> {
            current.cursorModel = "after";
            throw new IllegalArgumentException("rejected");
        }));
        assertEquals("before", store.read().cursorModel);
    }

    private SystemSettingsStore newStore() {
        SystemSettingsStore instance = new SystemSettingsStore();
        instance.configurationDirectory = data.resolve("configuration").toString();
        instance.keyFile = key.toString();
        instance.initialize();
        return instance;
    }

    private static SystemSettings settings() {
        SystemSettings settings = new SystemSettings();
        settings.id = UUID.randomUUID();
        settings.createdAt = LocalDateTime.now();
        return settings;
    }
}
