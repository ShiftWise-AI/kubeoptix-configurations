package com.shiftwise.ai.kubeoptix.documents;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

@ApplicationScoped
class DocumentStore {
    private static final ReentrantLock JVM_LOCK = new ReentrantLock();
    private static final String FILE = "documents.json";

    @Inject
    ObjectMapper mapper;

    @ConfigProperty(name = "kubeoptix.storage.configuration-dir", defaultValue = "/app/data/configuration")
    String configurationDirectory;

    private final ThreadLocal<State> transaction = new ThreadLocal<>();
    private State cached;
    private FileRevision revision;

    @RegisterForReflection
    @JsonPropertyOrder({ "schemaVersion", "revision", "authors", "customers", "documents", "versions",
            "records", "documentVersions", "drafts", "components", "operations" })
    public static class State {
        public int schemaVersion = 1;
        public long revision;
        public Map<UUID, Author> authors = new LinkedHashMap<>();
        public Map<UUID, Customer> customers = new LinkedHashMap<>();
        public Map<String, Document> documents = new LinkedHashMap<>();
        public Map<UUID, Version> versions = new LinkedHashMap<>();
        public Map<UUID, DocumentRecord> records = new LinkedHashMap<>();
        public Map<UUID, DocumentVersion> documentVersions = new LinkedHashMap<>();
        public Map<UUID, DocumentDraft> drafts = new LinkedHashMap<>();
        public Map<UUID, DocumentVersionComponent> components = new LinkedHashMap<>();
        public Map<UUID, DocumentVersionOperation> operations = new LinkedHashMap<>();
    }

    @FunctionalInterface
    interface Work<T> {
        T execute() throws Exception;
    }

    <T> T transaction(boolean write, Work<T> work) throws Exception {
        if (transaction.get() != null) {
            return work.execute();
        }
        JVM_LOCK.lock();
        try {
            Path path = Path.of(configurationDirectory);
            if (!path.isAbsolute() || !path.equals(path.normalize()) || path.equals(path.getRoot())) {
                throw new IOException("Invalid document storage directory");
            }
            return withDirectory(path, handle -> {
                Set<OpenOption> options = Set.of(StandardOpenOption.CREATE, StandardOpenOption.READ,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                try (SeekableByteChannel channel = handle.newByteChannel(Path.of(".documents.lock"), options)) {
                    if (!(channel instanceof FileChannel file)) {
                        throw new IOException("Document filesystem does not support locking");
                    }
                    try (FileLock ignored = file.lock()) {
                        State loaded = load(handle);
                        State working = write ? mapper.readValue(mapper.writeValueAsBytes(loaded), State.class) : loaded;
                        transaction.set(working);
                        try {
                            T result = work.execute();
                            if (write) {
                                working.revision++;
                                save(handle, working);
                            }
                            return result;
                        } finally {
                            transaction.remove();
                        }
                    }
                }
            });
        } catch (IOException | SecurityException exception) {
            throw new DocumentApiException(503, "CONTENT_STORE_UNAVAILABLE", "Document storage is unavailable");
        } finally {
            JVM_LOCK.unlock();
        }
    }

    State state() {
        State current = transaction.get();
        if (current == null) {
            throw new IllegalStateException("Document operation outside storage transaction");
        }
        return current;
    }

    void add(Author value) {
        value.id = UUID.randomUUID();
        value.createdAt = LocalDateTime.now();
        state().authors.put(value.id, value);
    }

    void add(Customer value) {
        value.id = UUID.randomUUID();
        value.createdAt = LocalDateTime.now();
        state().customers.put(value.id, value);
    }

    void add(Document value) {
        value.createdAt = LocalDateTime.now();
        state().documents.put(value.documentName, value);
    }

    void add(Version value) {
        value.id = UUID.randomUUID();
        value.createdAt = LocalDateTime.now();
        state().versions.put(value.id, value);
    }

    void add(DocumentRecord value) {
        value.id = UUID.randomUUID();
        value.createdAt = LocalDateTime.now();
        value.updatedAt = value.createdAt;
        state().records.put(value.id, value);
    }

    void add(DocumentDraft value) {
        value.id = UUID.randomUUID();
        value.updatedAt = LocalDateTime.now();
        state().drafts.put(value.id, value);
    }

    void add(DocumentVersion value) {
        value.id = UUID.randomUUID();
        value.createdAt = LocalDateTime.now();
        state().documentVersions.put(value.id, value);
    }

    void add(DocumentVersionComponent value) {
        value.id = UUID.randomUUID();
        state().components.put(value.id, value);
    }

    void add(DocumentVersionOperation value) {
        value.id = UUID.randomUUID();
        value.createdAt = LocalDateTime.now();
        state().operations.put(value.id, value);
    }

    private State load(SecureDirectoryStream<Path> directory) throws IOException {
        FileRevision current = revision(directory);
        if (cached != null && current != null && current.equals(revision)) {
            return cached;
        }
        State loaded;
        if (current == null) {
            if (revision != null) {
                throw new IOException("Document storage disappeared");
            }
            loaded = new State();
        } else {
            try (SeekableByteChannel channel = directory.newByteChannel(Path.of(FILE),
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                    InputStream stream = Channels.newInputStream(channel)) {
                loaded = mapper.readValue(stream, State.class);
            }
            if (loaded.schemaVersion != 1 || loaded.revision < 0) {
                throw new IOException("Unsupported document storage schema");
            }
        }
        cached = loaded;
        revision = current;
        return loaded;
    }

    private void save(SecureDirectoryStream<Path> directory, State state) throws IOException {
        if (!Objects.equals(revision, revision(directory))) {
            throw new IOException("Document storage changed concurrently");
        }
        byte[] content = mapper.writeValueAsBytes(state);
        State validated = mapper.readValue(content, State.class);
        if (validated.schemaVersion != 1 || validated.revision != state.revision) {
            throw new IOException("Document storage validation failed");
        }
        Path temporary = Path.of(".documents-" + UUID.randomUUID() + ".tmp");
        boolean created = false;
        try {
            Set<OpenOption> options = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS);
            try (SeekableByteChannel channel = directory.newByteChannel(temporary, options)) {
                created = true;
                ByteBuffer buffer = ByteBuffer.wrap(content);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                if (!(channel instanceof FileChannel file)) {
                    throw new IOException("Document filesystem does not support fsync");
                }
                file.force(true);
            }
            try (SeekableByteChannel channel = directory.newByteChannel(temporary,
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                    InputStream stream = Channels.newInputStream(channel)) {
                State written = mapper.readValue(stream, State.class);
                if (written.revision != state.revision || written.schemaVersion != 1) {
                    throw new IOException("Document storage verification failed");
                }
            }
            if (!Objects.equals(revision, revision(directory))) {
                throw new IOException("Document storage changed concurrently");
            }
            directory.move(temporary, directory, Path.of(FILE));
            created = false;
            try (SeekableByteChannel channel = directory.newByteChannel(Path.of("."),
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))) {
                if (!(channel instanceof FileChannel file)) {
                    throw new IOException("Document filesystem does not support directory fsync");
                }
                file.force(true);
            }
            cached = validated;
            revision = revision(directory);
        } finally {
            if (created) {
                directory.deleteFile(temporary);
            }
        }
    }

    private FileRevision revision(SecureDirectoryStream<Path> directory) throws IOException {
        try {
            BasicFileAttributes attributes = directory.getFileAttributeView(Path.of(FILE),
                    BasicFileAttributeView.class, LinkOption.NOFOLLOW_LINKS).readAttributes();
            if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
                throw new IOException("Invalid document storage file");
            }
            if (attributes.fileKey() == null) {
                try {
                    MessageDigest digest = MessageDigest.getInstance("SHA-256");
                    try (SeekableByteChannel channel = directory.newByteChannel(Path.of(FILE),
                            Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                            InputStream stream = new DigestInputStream(Channels.newInputStream(channel), digest)) {
                        stream.transferTo(java.io.OutputStream.nullOutputStream());
                    }
                    return new FileRevision(null, attributes.size(), attributes.lastModifiedTime().toMillis(),
                            HexFormat.of().formatHex(digest.digest()));
                } catch (NoSuchAlgorithmException exception) {
                    throw new IOException("SHA-256 is unavailable", exception);
                }
            }
            return new FileRevision(attributes.fileKey(), attributes.size(), attributes.lastModifiedTime().toMillis(), null);
        } catch (java.nio.file.NoSuchFileException exception) {
            return null;
        }
    }

    private record FileRevision(Object fileKey, long size, long modified, String fallback) {
    }

    @FunctionalInterface
    private interface DirectoryWork<T> {
        T execute(SecureDirectoryStream<Path> directory) throws Exception;
    }

    private static <T> T withDirectory(Path path, DirectoryWork<T> work) throws Exception {
        try (DirectoryStream<Path> root = Files.newDirectoryStream(path.getRoot())) {
            if (!(root instanceof SecureDirectoryStream<Path> secureRoot)) {
                throw new IOException("Secure directory access is unavailable");
            }
            return withDirectory(secureRoot, path, 0, work);
        }
    }

    private static <T> T withDirectory(SecureDirectoryStream<Path> directory, Path path, int index,
            DirectoryWork<T> work) throws Exception {
        if (index == path.getNameCount()) {
            return work.execute(directory);
        }
        try (SecureDirectoryStream<Path> child = directory.newDirectoryStream(path.getName(index),
                LinkOption.NOFOLLOW_LINKS)) {
            return withDirectory(child, path, index + 1, work);
        }
    }
}
