package com.shiftwise.ai.kubeoptix.health;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.UUID;

import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.Readiness;

import jakarta.enterprise.context.ApplicationScoped;

@Readiness
@ApplicationScoped
public class ReadinessHealthCheck implements HealthCheck {

    @ConfigProperty(name = "kubeoptix.storage.configuration-dir", defaultValue = "/app/data/configuration")
    String configurationDirectory;

    @Override
    public HealthCheckResponse call() {
        try {
            Path path = Path.of(configurationDirectory);
            if (!path.isAbsolute() || !path.equals(path.normalize()) || path.equals(path.getRoot())) {
                throw new IOException("Invalid storage directory");
            }
            checkWritable(path);
        } catch (IOException | SecurityException | InvalidPathException e) {
            return HealthCheckResponse.down("kubeoptix-configurations-ready");
        }
        return HealthCheckResponse.up("kubeoptix-configurations-ready");
    }

    private static void checkWritable(Path path) throws IOException {
        try (DirectoryStream<Path> root = Files.newDirectoryStream(path.getRoot())) {
            if (!(root instanceof SecureDirectoryStream<Path> secureRoot)) {
                throw new IOException("Secure directory access is unavailable");
            }
            checkWritable(secureRoot, path, 0);
        }
    }

    private static void checkWritable(SecureDirectoryStream<Path> directory, Path path, int index)
            throws IOException {
        if (index < path.getNameCount()) {
            try (SecureDirectoryStream<Path> child = directory.newDirectoryStream(path.getName(index),
                    LinkOption.NOFOLLOW_LINKS)) {
                checkWritable(child, path, index + 1);
            }
            return;
        }

        Path probe = path.getFileSystem().getPath(".readiness-" + UUID.randomUUID());
        Set<OpenOption> options = Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        try (SeekableByteChannel channel = directory.newByteChannel(probe, options)) {
            try {
                ByteBuffer data = ByteBuffer.wrap(new byte[] { 1 });
                if (channel.write(data) != 1) {
                    throw new IOException("Unable to write readiness probe");
                }
            } finally {
                directory.deleteFile(probe);
            }
        }
    }
}
