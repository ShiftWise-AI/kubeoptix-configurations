package com.shiftwise.ai.kubeoptix.documents;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.AuthorSnapshot;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.CustomerSnapshot;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DocumentMetadata;

import io.quarkus.runtime.annotations.RegisterForReflection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

@ApplicationScoped
public class LegacyDocumentMigrationService {

    private static final Pattern LEGACY_SUFFIX = Pattern.compile(
            "::[0-9a-fA-F-]{36}::[0-9a-fA-F-]{36}$");

    @Inject
    ObjectMapper objectMapper;

    @Inject
    DocumentStore store;

    public MigrationResult migrateAll(String actor) {
        List<Document> legacyDocuments = store.state().documents.values().stream()
                .filter(document -> document.deletedAt == null).toList();
        Map<String, List<Document>> grouped = legacyDocuments.stream()
                .collect(Collectors.groupingBy(
                        document -> baseName(document.documentName),
                        LinkedHashMap::new,
                        Collectors.toList()));

        int documents = 0;
        int versions = 0;
        int conflicts = 0;
        int skipped = 0;
        for (Map.Entry<String, List<Document>> entry : grouped.entrySet()) {
            if (store.state().records.values().stream().anyMatch(document -> document.name.equals(entry.getKey()))) {
                skipped++;
                continue;
            }
            List<Document> sources = entry.getValue();
            DocumentMetadata metadata = migratedMetadata(sources);
            DocumentRecord document = new DocumentRecord();
            document.name = entry.getKey();
            document.title = metadata.title();
            document.description = metadata.description();
            document.projectManager = metadata.projectManager();
            document.locale = metadata.locale();
            store.add(document);
            documents++;

            List<LegacyVersion> migrated = sourceVersions(sources);
            boolean conflicting = hasConflictingVersions(migrated);
            if (conflicting) {
                conflicts++;
            }
            long sequence = 0;
            for (LegacyVersion source : migrated) {
                sequence++;
                createVersion(document, source, metadata, sequence, actor);
                versions++;
            }
            if (!conflicting && !migrated.isEmpty()) {
                long latestSequence = sequence;
                document.currentVersionId = store.state().documentVersions.values().stream()
                        .filter(version -> version.document == document && version.sequence == latestSequence)
                        .findFirst().orElseThrow().id;
            }
        }
        return new MigrationResult(documents, versions, conflicts, skipped);
    }

    private static String baseName(String name) {
        return LEGACY_SUFFIX.matcher(name).replaceFirst("");
    }

    private List<LegacyVersion> sourceVersions(List<Document> documents) {
        List<Version> versions = new ArrayList<>();
        for (Document document : documents) {
            versions.addAll(store.state().versions.values().stream()
                    .filter(version -> version.document == document).toList());
        }
        Map<LegacyVersionContent, LegacyVersion> unique = new LinkedHashMap<>();
        for (Version version : versions.stream()
                .sorted(Comparator.comparing((Version version) -> version.createdAt)
                        .thenComparing(version -> version.id.toString()))
                .toList()) {
            LegacyVersionContent key = new LegacyVersionContent(
                    version.versionNumber, version.description, version.markdownContent);
            unique.putIfAbsent(key, new LegacyVersion(
                    version.versionNumber,
                    version.description,
                    version.markdownContent,
                    version.createdAt));
        }
        return new ArrayList<>(unique.values());
    }

    private static boolean hasConflictingVersions(List<LegacyVersion> versions) {
        return versions.stream()
                .collect(Collectors.groupingBy(LegacyVersion::versionNumber, Collectors.toSet()))
                .values().stream()
                .anyMatch(variants -> variants.size() > 1);
    }

    private DocumentMetadata migratedMetadata(List<Document> documents) {
        Document first = documents.getFirst();
        List<AuthorSnapshot> authors = documents.stream()
                .map(document -> document.author)
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(
                        author -> author.id,
                        author -> new AuthorSnapshot(author.id, author.name, author.position, author.email),
                        (left, right) -> left,
                        LinkedHashMap::new))
                .values().stream()
                .toList();
        LinkedHashSet<UUID> customerIds = documents.stream()
                .map(document -> document.customer)
                .filter(Objects::nonNull)
                .map(customer -> customer.id)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        String customerName = documents.stream()
                .map(document -> document.costumer)
                .filter(value -> value != null && !value.isBlank())
                .distinct()
                .collect(Collectors.joining(", "));
        return new DocumentMetadata(
                first.title,
                first.title,
                first.projectManager,
                new CustomerSnapshot(customerName, new ArrayList<>(customerIds)),
                authors,
                "unknown",
                "migrated",
                "migrated-current-metadata",
                false);
    }

    private void createVersion(
            DocumentRecord document,
            LegacyVersion source,
            DocumentMetadata metadata,
            long sequence,
            String actor) {
        byte[] report = source.markdownContent() == null
                ? new byte[0]
                : source.markdownContent().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String reportChecksum = sha256(report);
        List<Map<String, Object>> manifest = List.of(Map.of(
                "type", "report",
                "path", "report.md",
                "ordinal", 0,
                "mediaType", "text/markdown",
                "sizeBytes", report.length,
                "sha256", reportChecksum));

        DocumentVersion version = new DocumentVersion();
        version.document = document;
        version.sequence = sequence;
        version.versionLabel = source.versionNumber();
        version.description = source.description();
        version.metadataSnapshot = json(metadata);
        version.manifestSha256 = sha256(json(manifest));
        version.sizeBytes = report.length;
        version.completenessStatus = source.markdownContent() == null
                ? "incomplete"
                : "complete";
        version.provenance = "migrated-current-metadata";
        version.createdBy = actor == null || actor.isBlank() ? "legacy-migration" : actor;
        store.add(version);

        DocumentVersionComponent component = new DocumentVersionComponent();
        component.version = version;
        component.componentType = "report";
        component.logicalPath = "report.md";
        component.ordinal = 0;
        component.mediaType = "text/markdown";
        component.contentText = source.markdownContent() == null ? "" : source.markdownContent();
        component.sha256 = reportChecksum;
        component.sizeBytes = report.length;
        component.metadata = json(Map.of(
                "appendices", "not-captured",
                "assets", "not-captured",
                "metadataHistoricallyReliable", false));
        store.add(component);
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Legacy document metadata cannot be serialized", exception);
        }
    }

    private String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String sha256(String value) {
        return sha256(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @RegisterForReflection
    public record MigrationResult(int documentsMigrated, int versionsMigrated, int conflicts, int skipped) {
    }

    private record LegacyVersion(
            String versionNumber,
            String description,
            String markdownContent,
            java.time.LocalDateTime createdAt) {
    }

    private record LegacyVersionContent(String versionNumber, String description, String markdownContent) {
    }
}
