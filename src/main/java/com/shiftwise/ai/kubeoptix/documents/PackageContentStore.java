package com.shiftwise.ai.kubeoptix.documents;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.Channels;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.InvalidPathException;
import java.nio.file.attribute.BasicFileAttributeView;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

import org.eclipse.microprofile.config.inject.ConfigProperty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.VersionComponentRequest;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

@ApplicationScoped
class PackageContentStore {
    private static final int MAX_MANIFEST_BYTES = 16 * 1024 * 1024;

    @ConfigProperty(name = "kubeoptix.storage.configuration-dir", defaultValue = "/app/data/configuration")
    String configurationDirectory;

    @Inject
    ObjectMapper objectMapper;

    void validateNamespace(String metadata) {
        if (metadata == null || !metadata.stripLeading().startsWith("{")) {
            return;
        }
        JsonNode node;
        try {
            node = objectMapper.readTree(metadata);
        } catch (JsonProcessingException exception) {
            return; // Legacy component metadata is an opaque string.
        }
        if (node == null || !node.isObject() || !node.has("namespace")) {
            return;
        }
        JsonNode namespaceNode = node.get("namespace");
        if (!namespaceNode.isTextual() || !namespaceNode.textValue().matches(
                "[a-z0-9](?:[-a-z0-9]{0,61}[a-z0-9])?")) {
            throw new DocumentApiException(400, "INVALID_MANIFEST", "Invalid collection namespace");
        }
        String namespace = namespaceNode.textValue();
        try {
            Path configuration = Path.of(configurationDirectory);
            if (!configuration.isAbsolute() || !configuration.normalize().equals(configuration)
                    || configuration.getParent() == null) {
                throw new IOException("Invalid configuration directory");
            }
            Path manifests = configuration.getParent().resolve("assessment/_collection-metadata");
            if (!withDirectory(manifests, directory -> containsNamespace(directory, namespace))) {
                throw new DocumentApiException(400, "INVALID_MANIFEST", "Collection namespace not found");
            }
        } catch (IOException | SecurityException exception) {
            throw new DocumentApiException(503, "CONTENT_STORE_UNAVAILABLE", "Collection manifests are unavailable");
        }
    }

    private boolean containsNamespace(SecureDirectoryStream<Path> manifests, String namespace) throws IOException {
        boolean found = false;
        for (Path entry : manifests) {
            Path name = entry.getFileName();
            if (!name.toString().startsWith("run-")) {
                continue;
            }
            var attributes = manifests.getFileAttributeView(name, BasicFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS).readAttributes();
            if (attributes.isSymbolicLink() || !attributes.isDirectory()) {
                throw new IOException("Invalid collection manifest directory");
            }
            try (SecureDirectoryStream<Path> run = manifests.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
                JsonNode artifacts = manifest(run).path("artifacts");
                if (!artifacts.isArray()) {
                    throw new IOException("Invalid collection manifest");
                }
                for (JsonNode artifact : artifacts) {
                    if (!namespace.equals(artifact.path("namespace").asText(null))) {
                        continue;
                    }
                    String path = artifact.path("path").asText("");
                    try {
                        Path relative = Path.of(path);
                        if (path.isBlank() || path.contains("\\") || relative.isAbsolute()
                                || !relative.normalize().equals(relative) || relative.getNameCount() < 2
                                || !relative.getName(0).toString().equals(namespace)
                                || artifact.path("producer").asText("").isBlank()
                                || !artifact.path("sha256").asText("").matches("[0-9a-fA-F]{64}")) {
                            throw new IOException("Invalid collection artifact metadata");
                        }
                    } catch (InvalidPathException exception) {
                        throw new IOException("Invalid collection artifact path", exception);
                    }
                    found = true;
                }
            }
        }
        return found;
    }

    byte[] read(VersionComponentRequest request) {
        try {
            Path configuration = Path.of(configurationDirectory);
            if (!configuration.isAbsolute() || !configuration.normalize().equals(configuration)
                    || configuration.getParent() == null) {
                throw new IOException("Invalid configuration directory");
            }
            Path logicalPath = Path.of(request.path());
            if (logicalPath.isAbsolute() || !logicalPath.normalize().equals(logicalPath)
                    || logicalPath.startsWith("..") || logicalPath.toString().isBlank()) {
                throw new DocumentApiException(400, "INVALID_MANIFEST", "Invalid component path");
            }
            Path reports = configuration.getParent().resolve("reports");
            byte[] result = withDirectory(reports, directory -> findPackage(directory, logicalPath, request));
            if (result == null && request.uploadId().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,255}")) {
                result = withDirectory(reports, directory -> findReport(directory, logicalPath, request));
            }
            if (result == null) {
                throw new DocumentApiException(503, "CONTENT_STORE_UNAVAILABLE", "Content upload is not available");
            }
            return result;
        } catch (IOException | SecurityException exception) {
            throw new DocumentApiException(503, "CONTENT_STORE_UNAVAILABLE",
                    "Content upload " + request.uploadId() + " is not available");
        }
    }

    private byte[] findPackage(SecureDirectoryStream<Path> reports, Path logicalPath, VersionComponentRequest request)
            throws IOException {
        SecureDirectoryStream<Path> packages;
        try {
            packages = reports.newDirectoryStream(Path.of(".document-packages"), LinkOption.NOFOLLOW_LINKS);
        } catch (java.nio.file.NoSuchFileException exception) {
            return null;
        }
        try (packages) {
            return find(packages, logicalPath, request);
        }
    }

    private byte[] find(SecureDirectoryStream<Path> packages, Path logicalPath, VersionComponentRequest request)
            throws IOException {
        byte[] result = null;
        for (Path entry : packages) {
            Path name = entry.getFileName();
            var attributes = packages.getFileAttributeView(name, BasicFileAttributeView.class,
                    LinkOption.NOFOLLOW_LINKS).readAttributes();
            if (attributes.isSymbolicLink()) {
                throw new IOException("Symlink in package directory");
            }
            if (!attributes.isDirectory()) {
                continue;
            }
            try (SecureDirectoryStream<Path> packageDirectory = packages.newDirectoryStream(name,
                    LinkOption.NOFOLLOW_LINKS)) {
                JsonNode manifest = manifest(packageDirectory);
                if (!request.uploadId().equals(manifest.path("uploadId").asText(null))) {
                    continue;
                }
                if (result != null) {
                    throw new IOException("Duplicate upload identifier");
                }
                JsonNode components = manifest.path("components");
                if (!components.isArray()) {
                    throw new IOException("Invalid package manifest");
                }
                JsonNode match = null;
                for (JsonNode component : components) {
                    if (request.path().equals(component.path("logicalPath").asText(null))) {
                        if (match != null) {
                            throw new IOException("Duplicate package component");
                        }
                        match = component;
                    }
                }
                if (match == null || !request.type().equalsIgnoreCase(match.path("type").asText(""))
                        || !request.mediaType().equals(match.path("mimeType").asText(""))) {
                    throw new DocumentApiException(400, "INVALID_MANIFEST", "Package component metadata does not match");
                }
                JsonNode sizeNode = match.path("size");
                String checksum = match.path("sha256").asText("");
                if (!sizeNode.isIntegralNumber() || !sizeNode.canConvertToInt()
                        || sizeNode.intValue() < 0 || sizeNode.intValue() == Integer.MAX_VALUE
                        || !checksum.matches("[0-9a-fA-F]{64}")) {
                    throw new IOException("Invalid package component metadata");
                }
                try (SecureDirectoryStream<Path> componentsDirectory = packageDirectory.newDirectoryStream(
                        logicalPath.getFileSystem().getPath("components"), LinkOption.NOFOLLOW_LINKS)) {
                    result = readComponent(componentsDirectory, logicalPath, 0, sizeNode.intValue());
                }
                if (result.length != sizeNode.intValue() || !checksum.equalsIgnoreCase(sha256(result))) {
                    throw new DocumentApiException(422, "CHECKSUM_MISMATCH", "Package component checksum mismatch");
                }
            }
        }
        return result;
    }

    private JsonNode manifest(SecureDirectoryStream<Path> directory) throws IOException {
        return manifest(directory, Path.of("manifest.json"));
    }

    private JsonNode manifest(SecureDirectoryStream<Path> directory, Path file) throws IOException {
        try (SeekableByteChannel channel = directory.newByteChannel(file,
                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                InputStream stream = Channels.newInputStream(channel)) {
            byte[] data = stream.readNBytes(MAX_MANIFEST_BYTES + 1);
            if (data.length > MAX_MANIFEST_BYTES) {
                throw new IOException("Package manifest is too large");
            }
            JsonNode result = objectMapper.readTree(data);
            if (result == null || !result.isObject()) {
                throw new IOException("Invalid package manifest");
            }
            return result;
        }
    }

    private byte[] findReport(SecureDirectoryStream<Path> reports, Path logicalPath, VersionComponentRequest request)
            throws IOException {
        JsonNode manifest;
        try {
            manifest = manifest(reports, Path.of(request.uploadId() + ".manifest.json"));
        } catch (java.nio.file.NoSuchFileException exception) {
            return null;
        }
        JsonNode components = manifest.path("components");
        String manifestChecksum = manifest.path("manifestSha256").asText("");
        if (!components.isArray() || !manifestChecksum.matches("[0-9a-fA-F]{64}")
                || !manifestChecksum.equalsIgnoreCase(sha256(objectMapper.writeValueAsBytes(components)))) {
            throw new DocumentApiException(422, "CHECKSUM_MISMATCH", "Report manifest checksum mismatch");
        }
        JsonNode match = null;
        long total = 0;
        for (JsonNode component : components) {
            JsonNode size = component.path("sizeBytes");
            if (!size.isIntegralNumber() || !size.canConvertToLong() || size.longValue() < 0
                    || Long.MAX_VALUE - total < size.longValue()) {
                throw new IOException("Invalid report component size");
            }
            total += size.longValue();
            if (request.path().equals(component.path("path").asText(null))) {
                if (match != null) {
                    throw new IOException("Duplicate report component");
                }
                match = component;
            }
        }
        if (!manifest.path("sizeBytes").isIntegralNumber() || !manifest.path("sizeBytes").canConvertToLong()
                || manifest.path("sizeBytes").longValue() != total) {
            throw new IOException("Invalid report manifest size");
        }
        if (match == null || !request.type().equalsIgnoreCase(match.path("type").asText(""))
                || !request.mediaType().equals(match.path("mediaType").asText(""))
                || (request.ordinal() != null && request.ordinal() != match.path("ordinal").asInt(-1))) {
            throw new DocumentApiException(400, "INVALID_MANIFEST", "Report component metadata does not match");
        }
        JsonNode size = match.path("sizeBytes");
        String checksum = match.path("sha256").asText("");
        if (!size.canConvertToInt() || size.intValue() == Integer.MAX_VALUE
                || !checksum.matches("[0-9a-fA-F]{64}")) {
            throw new IOException("Invalid report component metadata");
        }
        byte[] content = readComponent(reports, logicalPath, 0, size.intValue());
        if (content.length != size.intValue() || !checksum.equalsIgnoreCase(sha256(content))) {
            throw new DocumentApiException(422, "CHECKSUM_MISMATCH", "Report component checksum mismatch");
        }
        return content;
    }

    private byte[] readComponent(SecureDirectoryStream<Path> directory, Path path, int index, int size)
            throws IOException {
        Path name = path.getName(index);
        if (index + 1 < path.getNameCount()) {
            try (SecureDirectoryStream<Path> child = directory.newDirectoryStream(name, LinkOption.NOFOLLOW_LINKS)) {
                return readComponent(child, path, index + 1, size);
            }
        }
        try (SeekableByteChannel channel = directory.newByteChannel(name,
                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
                InputStream stream = Channels.newInputStream(channel)) {
            return stream.readNBytes(size + 1);
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    @FunctionalInterface
    private interface DirectoryOperation<T> {
        T apply(SecureDirectoryStream<Path> directory) throws IOException;
    }

    private static <T> T withDirectory(Path path, DirectoryOperation<T> operation) throws IOException {
        try (DirectoryStream<Path> root = Files.newDirectoryStream(path.getRoot())) {
            if (!(root instanceof SecureDirectoryStream<Path> secureRoot)) {
                throw new IOException("Secure directory access is unavailable");
            }
            return withDirectory(secureRoot, path, 0, operation);
        }
    }

    private static <T> T withDirectory(SecureDirectoryStream<Path> directory, Path path, int index,
            DirectoryOperation<T> operation) throws IOException {
        if (index == path.getNameCount()) {
            return operation.apply(directory);
        }
        try (SecureDirectoryStream<Path> child = directory.newDirectoryStream(path.getName(index),
                LinkOption.NOFOLLOW_LINKS)) {
            return withDirectory(child, path, index + 1, operation);
        }
    }
}
