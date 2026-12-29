package com.shiftwise.ai.kubeoptix.settings;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

@ApplicationScoped
public class SystemSettingsStore {
    private static final String SETTINGS_FILE = "settings.xml";
    private static final ReentrantLock UPDATE_LOCK = new ReentrantLock();
    @ConfigProperty(name = "kubeoptix.storage.configuration-dir", defaultValue = "/app/data/configuration")
    String configurationDirectory;

    @ConfigProperty(name = "kubeoptix.settings.key-file", defaultValue = "/run/secrets/kubeoptix/settings-key")
    String keyFile;

    private Path directory;
    private SecretKeySpec key;
    private SecureRandom random;

    void start(@Observes StartupEvent ignored) {
        initialize();
    }

    synchronized void initialize() {
        try {
            Path path = Path.of(configurationDirectory);
            if (!path.isAbsolute() || !path.equals(path.normalize()) || path.equals(path.getRoot())) {
                throw new IOException("Invalid configuration directory");
            }
            withDirectory(path.getParent(), parent -> {
                try {
                    Files.createDirectory(path);
                } catch (java.nio.file.FileAlreadyExistsException ignored) {
                    // The existing directory is opened without following symlinks below.
                }
                return null;
            });
            withDirectory(path, directory -> null);
            byte[] keyBytes = Base64.getDecoder().decode(Files.readString(Path.of(keyFile)).trim());
            if (keyBytes.length != 32) {
                throw new IOException("Settings encryption key must contain 32 bytes");
            }
            key = new SecretKeySpec(keyBytes, "AES");
            java.util.Arrays.fill(keyBytes, (byte) 0);
            random = new SecureRandom();
            directory = path;
            read();
        } catch (IOException | GeneralSecurityException | IllegalArgumentException | SecurityException exception) {
            throw new IllegalStateException("Cannot initialize settings storage", exception);
        }
    }

    synchronized SystemSettings read() {
        try {
            return withDirectory(directory, this::read);
        } catch (IOException | GeneralSecurityException exception) {
            throw new IllegalStateException("Cannot read settings storage", exception);
        }
    }

    synchronized <T> T update(Function<SystemSettings, Update<T>> change) {
        UPDATE_LOCK.lock();
        try {
            return withDirectory(directory, handle -> {
                Set<OpenOption> options = Set.of(StandardOpenOption.CREATE, StandardOpenOption.READ,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                try (SeekableByteChannel channel = handle.newByteChannel(
                        directory.getFileSystem().getPath(".settings.lock"), options)) {
                    if (!(channel instanceof FileChannel file)) {
                        throw new IOException("Settings filesystem does not support locking");
                    }
                    try (FileLock ignored = file.lock()) {
                        SystemSettings current = read(handle);
                        Update<T> result = Objects.requireNonNull(change.apply(current));
                        write(handle, result.settings());
                        return result.value();
                    }
                }
            });
        } catch (IOException | GeneralSecurityException exception) {
            throw new IllegalStateException("Cannot write settings storage", exception);
        } finally {
            UPDATE_LOCK.unlock();
        }
    }

    record Update<T>(SystemSettings settings, T value) {
    }

    private SystemSettings read(SecureDirectoryStream<Path> handle) throws IOException, GeneralSecurityException {
        Path name = directory.getFileSystem().getPath(SETTINGS_FILE);
        Properties properties = new Properties();
        try (SeekableByteChannel channel = handle.newByteChannel(name,
                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                InputStream stream = Channels.newInputStream(channel)) {
            properties.loadFromXML(stream);
        } catch (java.nio.file.NoSuchFileException exception) {
            return null;
        }

        try {
            if (!"1".equals(required(properties, "schemaVersion"))) {
                throw new IOException("Unsupported settings schema version");
            }
            SystemSettings settings = new SystemSettings();
            settings.id = UUID.fromString(required(properties, "id"));
            settings.createdAt = LocalDateTime.parse(required(properties, "createdAt"));
            settings.language = required(properties, "language");
            settings.cursorApiKey = decrypt(properties.getProperty("cursorApiKey"));
            settings.cursorModel = properties.getProperty("cursorModel");
            settings.llmApiKey = decrypt(properties.getProperty("llmApiKey"));
            settings.llmModel = properties.getProperty("llmModel");
            settings.llmBaseUrl = properties.getProperty("llmBaseUrl");
            String provider = properties.getProperty("llmProvider");
            settings.llmProvider = provider == null ? null : LlmProvider.valueOf(provider);
            settings.status = SettingsStatus.valueOf(required(properties, "status"));
            settings.defaultExtractionMethod = ExtractionMethod.valueOf(required(properties, "defaultExtractionMethod"));
            String anonymize = required(properties, "anonymizeApplicationLogs");
            if (!anonymize.equals("true") && !anonymize.equals("false")) {
                throw new IOException("Invalid settings boolean");
            }
            settings.anonymizeApplicationLogs = Boolean.parseBoolean(anonymize);
            String logo = properties.getProperty("logo");
            settings.logo = logo == null ? null : Base64.getDecoder().decode(logo);
            return settings;
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid settings data", exception);
        }
    }

    private void write(SecureDirectoryStream<Path> handle, SystemSettings settings)
            throws IOException, GeneralSecurityException {
        Properties properties = new Properties();
        properties.setProperty("schemaVersion", "1");
        properties.setProperty("id", settings.id.toString());
        properties.setProperty("createdAt", settings.createdAt.toString());
        properties.setProperty("language", settings.language);
        put(properties, "cursorApiKey", encrypt(settings.cursorApiKey));
        put(properties, "cursorModel", settings.cursorModel);
        put(properties, "llmApiKey", encrypt(settings.llmApiKey));
        put(properties, "llmModel", settings.llmModel);
        put(properties, "llmBaseUrl", settings.llmBaseUrl);
        put(properties, "llmProvider", settings.llmProvider == null ? null : settings.llmProvider.name());
        properties.setProperty("status", settings.status.name());
        properties.setProperty("defaultExtractionMethod", settings.defaultExtractionMethod.name());
        properties.setProperty("anonymizeApplicationLogs", Boolean.toString(settings.anonymizeApplicationLogs));
        put(properties, "logo", settings.logo == null ? null : Base64.getEncoder().encodeToString(settings.logo));
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        properties.storeToXML(buffer, null, StandardCharsets.UTF_8);
        byte[] content = buffer.toByteArray();
        Properties validation = new Properties();
        validation.loadFromXML(new ByteArrayInputStream(content));

        Path temporary = directory.getFileSystem().getPath(".settings-" + UUID.randomUUID() + ".tmp");
        Path target = directory.getFileSystem().getPath(SETTINGS_FILE);
        boolean created = false;
        try {
            Set<OpenOption> options = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            try (SeekableByteChannel channel = handle.newByteChannel(temporary, options)) {
                created = true;
                ByteBuffer bytes = ByteBuffer.wrap(content);
                while (bytes.hasRemaining()) {
                    channel.write(bytes);
                }
                if (!(channel instanceof FileChannel file)) {
                    throw new IOException("Settings filesystem does not support fsync");
                }
                file.force(true);
            }
            Properties saved = new Properties();
            try (SeekableByteChannel channel = handle.newByteChannel(temporary,
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                    InputStream stream = Channels.newInputStream(channel)) {
                saved.loadFromXML(stream);
            }
            if (!validation.equals(saved)) {
                throw new IOException("Settings verification failed");
            }
            handle.move(temporary, handle, target);
            created = false;
            try (SeekableByteChannel channel = handle.newByteChannel(directory.getFileSystem().getPath("."),
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                if (!(channel instanceof FileChannel file)) {
                    throw new IOException("Settings filesystem does not support directory fsync");
                }
                file.force(true);
            }
        } finally {
            if (created) {
                handle.deleteFile(temporary);
            }
        }
    }

    private String encrypt(String value) throws GeneralSecurityException {
        if (value == null) {
            return null;
        }
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
        byte[] encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(nonce.length + encrypted.length)
                .put(nonce).put(encrypted).array());
    }

    private String decrypt(String value) throws GeneralSecurityException, IOException {
        if (value == null) {
            return null;
        }
        try {
            byte[] content = Base64.getDecoder().decode(value);
            if (content.length < 28) {
                throw new IOException("Invalid encrypted settings credential");
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, content, 0, 12));
            return new String(cipher.doFinal(content, 12, content.length - 12), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw new IOException("Invalid encrypted settings credential", exception);
        }
    }

    private static String required(Properties properties, String name) throws IOException {
        String value = properties.getProperty(name);
        if (value == null) {
            throw new IOException("Missing settings field: " + name);
        }
        return value;
    }

    private static void put(Properties properties, String key, String value) {
        if (value != null) {
            properties.setProperty(key, value);
        }
    }

    @FunctionalInterface
    private interface DirectoryOperation<T> {
        T apply(SecureDirectoryStream<Path> directory) throws IOException, GeneralSecurityException;
    }

    private static <T> T withDirectory(Path path, DirectoryOperation<T> operation)
            throws IOException, GeneralSecurityException {
        try (DirectoryStream<Path> root = Files.newDirectoryStream(path.getRoot())) {
            if (!(root instanceof SecureDirectoryStream<Path> secureRoot)) {
                throw new IOException("Secure directory access is unavailable");
            }
            return withDirectory(secureRoot, path, 0, operation);
        }
    }

    private static <T> T withDirectory(SecureDirectoryStream<Path> directory, Path path, int index,
            DirectoryOperation<T> operation) throws IOException, GeneralSecurityException {
        if (index == path.getNameCount()) {
            return operation.apply(directory);
        }
        try (SecureDirectoryStream<Path> child = directory.newDirectoryStream(path.getName(index),
                LinkOption.NOFOLLOW_LINKS)) {
            return withDirectory(child, path, index + 1, operation);
        }
    }
}
