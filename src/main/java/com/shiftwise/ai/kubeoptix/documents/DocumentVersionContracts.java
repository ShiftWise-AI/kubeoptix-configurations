package com.shiftwise.ai.kubeoptix.documents;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonAlias;

import io.quarkus.runtime.annotations.RegisterForReflection;

public final class DocumentVersionContracts {

    private DocumentVersionContracts() {
    }

    @RegisterForReflection
    public record AuthorSnapshot(UUID referenceId, String name, String position, String email) {
    }

    @RegisterForReflection
    public record CustomerSnapshot(String displayName, List<UUID> referenceIds) {
    }

    @RegisterForReflection
    public record DocumentMetadata(
            String title,
            String description,
            String projectManager,
            CustomerSnapshot customer,
            List<AuthorSnapshot> authors,
            String locale,
            String status,
            String provenance,
            Boolean metadataHistoricallyReliable,
            String costumer,
            List<UUID> authorIds,
            List<UUID> costumersListIds) {

        public DocumentMetadata(
                String title,
                String description,
                String projectManager,
                CustomerSnapshot customer,
                List<AuthorSnapshot> authors,
                String locale,
                String status,
                String provenance,
                Boolean metadataHistoricallyReliable) {
            this(title, description, projectManager, customer, authors, locale, status, provenance,
                    metadataHistoricallyReliable, null, null, null);
        }
    }

    @RegisterForReflection
    public record VersionComponentRequest(
            @JsonAlias("kind") String type,
            @JsonAlias("logicalPath") String path,
            Integer ordinal,
            @JsonAlias("mimeType") String mediaType,
            String content,
            String contentBase64,
            @JsonAlias("checksum") String sha256,
            String uploadId,
            String metadata) {
    }

    @RegisterForReflection
    public record DraftRequest(
            String description,
            DocumentMetadata metadata,
            List<VersionComponentRequest> components,
            UUID expectedCurrentVersionId) {
    }

    @RegisterForReflection
    public record PublishVersionRequest(
            UUID expectedCurrentVersionId,
            String description,
            DocumentMetadata metadata,
            List<VersionComponentRequest> components) {
    }

    @RegisterForReflection
    public record RestoreVersionRequest(
            UUID expectedCurrentVersionId,
            String description,
            Boolean replaceDraft) {
    }

    @RegisterForReflection
    public record CompareRequest(UUID otherVersionId) {
    }

    @RegisterForReflection
    public record VersionedDocumentResponse(
            UUID id,
            String alias,
            String name,
            String title,
            String description,
            String projectManager,
            String locale,
            UUID currentVersionId,
            UUID draftId,
            DraftResponse draft,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            LocalDateTime deletedAt) {
    }

    @RegisterForReflection
    public record DraftResponse(
            UUID id,
            UUID documentId,
            UUID expectedCurrentVersionId,
            DraftRequest draft,
            String updatedBy,
            LocalDateTime updatedAt,
            String etag,
            UUID baseVersionId,
            List<VersionComponentRequest> components) {
    }

    @RegisterForReflection
    public record ManifestComponentResponse(
            String type,
            String path,
            int ordinal,
            String mediaType,
            long sizeBytes,
            String sha256,
            String origin,
            String metadata) {
    }

    @RegisterForReflection
    public record ManifestResponse(
            UUID versionId,
            UUID documentId,
            long sequence,
            String versionLabel,
            String manifestSha256,
            long sizeBytes,
            String completenessStatus,
            String provenance,
            List<ManifestComponentResponse> components) {
    }

    @RegisterForReflection
    public record DocumentVersionResponse(
            UUID id,
            UUID documentId,
            long sequence,
            String versionLabel,
            UUID parentVersionId,
            UUID restoredFromVersionId,
            String description,
            DocumentMetadata metadata,
            String manifestSha256,
            long sizeBytes,
            String completenessStatus,
            String provenance,
            boolean current,
            LocalDateTime createdAt,
            String createdBy,
            String etag,
            List<ManifestComponentResponse> components) {
    }

    @RegisterForReflection
    public record ComponentDifference(
            String path,
            String operation,
            ManifestComponentResponse before,
            ManifestComponentResponse after) {
    }

    @RegisterForReflection
    public record VersionComparisonResponse(
            UUID leftVersionId,
            UUID rightVersionId,
            boolean metadataEqual,
            boolean manifestEqual,
            List<ComponentDifference> components) {
    }

    @RegisterForReflection
    public record ErrorResponse(String code, String message) {
    }
}
