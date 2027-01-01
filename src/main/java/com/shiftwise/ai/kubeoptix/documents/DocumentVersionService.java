package com.shiftwise.ai.kubeoptix.documents;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.CompareRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.ComponentDifference;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.CustomerSnapshot;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DocumentMetadata;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DocumentVersionResponse;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DraftRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DraftResponse;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.ManifestComponentResponse;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.ManifestResponse;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.PublishVersionRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.RestoreVersionRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.VersionComparisonResponse;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.VersionComponentRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.VersionedDocumentResponse;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

@ApplicationScoped
public class DocumentVersionService {

    private static final Set<String> COMPONENT_TYPES = Set.of("report", "appendix", "asset");
    private static final int CHECKSUM_LENGTH = 64;

    @Inject
    DocumentStore store;

    @Inject
    ObjectMapper objectMapper;

    @Inject
    PackageContentStore packageContentStore;

    public VersionedDocumentResponse create(DocumentRequest request, String actor) {
        if (request == null || isBlank(canonicalName(request))) {
            throw invalid("INVALID_MANIFEST", "name is required");
        }
        if (canonicalName(request).length() > 255
                || canonicalName(request).matches(".*[\\x00-\\x1F\\x7F\"].*")) {
            throw invalid("INVALID_MANIFEST", "name contains unsupported characters");
        }
        DraftRequest draft = request.draft() == null ? null : validateDraft(request.draft());
        DocumentMetadata metadata = validateMetadata(draft == null
                ? canonicalMetadata(request)
                : draft.metadata());
        if (store.state().records.values().stream().anyMatch(document -> document.name.equals(canonicalName(request)))) {
            throw conflict("DOCUMENT_CONFLICT", "Document name already exists: " + canonicalName(request));
        }

        DocumentRecord document = new DocumentRecord();
        document.name = canonicalName(request);
        document.title = metadata.title();
        document.description = metadata.description();
        document.projectManager = metadata.projectManager();
        document.locale = metadata.locale();
        store.add(document);
        if (draft != null) {
            persistDraft(document, draft, actor);
        }
        return documentResponse(document);
    }

    public List<VersionedDocumentResponse> listDocuments() {
        return store.state().records.values().stream().filter(document -> document.deletedAt == null)
                .map(this::documentResponse)
                .toList();
    }

    public VersionedDocumentResponse getDocument(UUID documentId) {
        return documentResponse(requiredDocument(documentId));
    }

    public VersionedDocumentResponse getDocumentByName(String name) {
        return documentResponse(requiredDocumentByName(name));
    }

    public DraftResponse putDraft(UUID documentId, DraftRequest request, String ifMatch, String actor) {
        DocumentRecord document = lockDocument(documentId);
        DocumentDraft existing = draft(document);
        if (existing != null && ifMatch != null && !normalizeEtag(ifMatch).equals(draftEtag(existing))) {
            throw new DocumentApiException(412, "DRAFT_CHANGED", "Draft was modified after it was read");
        }
        if (existing != null && ifMatch == null) {
            throw new DocumentApiException(412, "DRAFT_CHANGED", "If-Match is required when replacing a draft");
        }

        DraftRequest normalized = validateDraft(request);
        if (existing == null) {
            existing = persistDraft(document, normalized, actor);
        } else {
            existing.payload = json(normalized);
            existing.expectedCurrentVersionId = normalized.expectedCurrentVersionId();
            existing.updatedBy = actor(actor);
            existing.updatedAt = LocalDateTime.now();
        }
        return draftResponse(existing);
    }

    public DraftResponse getDraft(UUID documentId) {
        DocumentRecord document = requiredDocument(documentId);
        DocumentDraft draft = draft(document);
        if (draft == null) {
            throw notFound("DRAFT_NOT_FOUND", "Draft not found for document " + documentId);
        }
        return draftResponse(draft);
    }

    public void discardDraft(UUID documentId, String ifMatch) {
        DocumentDraft draft = draft(lockDocument(documentId));
        if (draft == null) {
            throw notFound("DRAFT_NOT_FOUND", "Draft not found for document " + documentId);
        }
        if (ifMatch != null && !normalizeEtag(ifMatch).equals(draftEtag(draft))) {
            throw new DocumentApiException(412, "DRAFT_CHANGED", "Draft was modified after it was read");
        }
        store.state().drafts.remove(draft.id);
    }

    public DocumentVersionResponse publish(
            UUID documentId, PublishVersionRequest request, String idempotencyKey, String actor) {
        requireIdempotencyKey(idempotencyKey);
        if (request == null) {
            throw invalid("INVALID_MANIFEST", "Publication payload is required");
        }
        DocumentRecord document = lockDocument(documentId);
        String payloadHash = sha256(json(request));
        DocumentVersionResponse replay = replay(document, idempotencyKey, "publish", payloadHash);
        if (replay != null) {
            return replay;
        }
        ensureExpectedVersion(document, request.expectedCurrentVersionId());

        PublishVersionRequest effectiveRequest = request;
        DocumentDraft draft = draft(document);
        if ((request.metadata() == null || request.components() == null) && draft != null) {
            DraftRequest draftRequest = fromJson(draft.payload, DraftRequest.class);
            effectiveRequest = new PublishVersionRequest(
                    request.expectedCurrentVersionId(),
                    request.description() != null ? request.description() : draftRequest.description(),
                    request.metadata() != null ? request.metadata() : draftRequest.metadata(),
                    request.components() != null ? request.components() : draftRequest.components());
        }
        if (isBlank(effectiveRequest.description())) {
            throw invalid("INVALID_MANIFEST", "description is required");
        }
        DocumentMetadata metadata = validateMetadata(effectiveRequest.metadata());
        List<ComponentData> components = validateComponents(effectiveRequest.components(), true);

        DocumentVersion version = persistVersion(
                document,
                effectiveRequest.description(),
                metadata,
                components,
                document.currentVersionId,
                null,
                "published",
                actor);
        persistOperation(document, idempotencyKey, "publish", payloadHash, version.id);
        document.currentVersionId = version.id;
        updateDocumentSnapshot(document, metadata);
        if (draft != null) {
            store.state().drafts.remove(draft.id);
        }
        return versionResponse(version);
    }

    public DocumentVersionResponse restore(
            UUID documentId,
            UUID sourceVersionId,
            RestoreVersionRequest request,
            String idempotencyKey,
            String actor) {
        requireIdempotencyKey(idempotencyKey);
        if (request == null) {
            throw invalid("INVALID_MANIFEST", "Restore payload is required");
        }
        DocumentRecord document = lockDocument(documentId);
        String payloadHash = sha256(json(request));
        DocumentVersionResponse replay = replay(document, idempotencyKey, "restore", payloadHash);
        if (replay != null) {
            return replay;
        }
        ensureExpectedVersion(document, request.expectedCurrentVersionId());

        DocumentVersion source = requiredVersion(document, sourceVersionId);
        if (!"complete".equals(source.completenessStatus)) {
            throw new DocumentApiException(422, "INCOMPLETE_VERSION",
                    "Version " + sourceVersionId + " cannot be restored");
        }
        DocumentDraft draft = draft(document);
        if (draft != null && !Boolean.TRUE.equals(request.replaceDraft())) {
            throw new DocumentApiException(412, "DRAFT_CHANGED",
                    "A pending draft requires explicit replacement before restore");
        }

        DocumentMetadata metadata = fromJson(source.metadataSnapshot, DocumentMetadata.class);
        if (Boolean.FALSE.equals(metadata.metadataHistoricallyReliable())) {
            throw new DocumentApiException(422, "INCOMPLETE_VERSION",
                    "Migrated version metadata requires reconciliation before restore");
        }
        List<ComponentData> sourceComponents = components(source).stream()
                .map(this::componentData)
                .toList();
        String description = isBlank(request.description())
                ? "Restored from version " + source.versionLabel
                : request.description();
        DocumentVersion version = persistVersion(
                document,
                description,
                metadata,
                sourceComponents,
                document.currentVersionId,
                source.id,
                "restored",
                actor);
        persistOperation(document, idempotencyKey, "restore", payloadHash, version.id);
        document.currentVersionId = version.id;
        updateDocumentSnapshot(document, metadata);
        if (draft != null && Boolean.TRUE.equals(request.replaceDraft())) {
            store.state().drafts.remove(draft.id);
        }
        return versionResponse(version);
    }

    public List<DocumentVersionResponse> listVersions(UUID documentId) {
        DocumentRecord document = requiredDocument(documentId);
        return store.state().documentVersions.values().stream().filter(version -> version.document == document)
                .sorted(Comparator.comparingLong((DocumentVersion version) -> version.sequence).reversed())
                .map(this::versionResponse)
                .toList();
    }

    public DocumentVersionResponse getVersion(UUID documentId, UUID versionId) {
        return versionResponse(requiredVersion(requiredStoredDocument(documentId), versionId));
    }

    public ManifestResponse getManifest(UUID documentId, UUID versionId) {
        DocumentVersion version = requiredVersion(requiredStoredDocument(documentId), versionId);
        verifyManifest(version);
        return new ManifestResponse(
                version.id,
                version.document.id,
                version.sequence,
                version.versionLabel,
                version.manifestSha256,
                version.sizeBytes,
                version.completenessStatus,
                version.provenance,
                componentResponses(version));
    }

    public VersionComparisonResponse compare(UUID documentId, UUID versionId, CompareRequest request) {
        DocumentRecord document = requiredStoredDocument(documentId);
        DocumentVersion left = requiredVersion(document, versionId);
        UUID otherId = request != null && request.otherVersionId() != null
                ? request.otherVersionId()
                : document.currentVersionId;
        if (otherId == null) {
            throw notFound("VERSION_NOT_FOUND", "No version is available for comparison");
        }
        DocumentVersion right = requiredVersion(document, otherId);
        Map<String, DocumentVersionComponent> leftComponents = indexedComponents(left);
        Map<String, DocumentVersionComponent> rightComponents = indexedComponents(right);
        List<String> paths = new ArrayList<>();
        paths.addAll(leftComponents.keySet());
        paths.addAll(rightComponents.keySet());

        List<ComponentDifference> differences = paths.stream()
                .distinct()
                .sorted()
                .map(path -> difference(path, leftComponents.get(path), rightComponents.get(path)))
                .filter(Objects::nonNull)
                .toList();
        return new VersionComparisonResponse(
                left.id,
                right.id,
                Objects.equals(left.metadataSnapshot, right.metadataSnapshot),
                Objects.equals(left.manifestSha256, right.manifestSha256),
                differences);
    }

    public ArchivePayload archive(UUID documentId, UUID versionId) {
        DocumentVersion version = requiredVersion(requiredStoredDocument(documentId), versionId);
        verifyManifest(version);
        List<DocumentVersionComponent> components = components(version);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(output)) {
                for (DocumentVersionComponent component : components) {
                    ZipEntry entry = new ZipEntry(component.logicalPath);
                    entry.setSize(component.sizeBytes);
                    zip.putNextEntry(entry);
                    zip.write(content(component));
                    zip.closeEntry();
                }
                byte[] manifest = objectMapper.writeValueAsBytes(getManifest(documentId, versionId));
                ZipEntry entry = new ZipEntry("manifest.json");
                entry.setSize(manifest.length);
                zip.putNextEntry(entry);
                zip.write(manifest);
                zip.closeEntry();
            }
            return new ArchivePayload(
                    output.toByteArray(),
                    "application/zip",
                    downloadName(version, "zip"));
        } catch (IOException exception) {
            throw unavailable("CONTENT_STORE_UNAVAILABLE", "Version archive could not be generated");
        }
    }

    public ArchivePayload pdf(UUID documentId, UUID versionId) {
        DocumentVersion version = requiredVersion(requiredStoredDocument(documentId), versionId);
        verifyManifest(version);
        List<DocumentVersionComponent> components = components(version);
        DocumentVersionComponent embeddedPdf = components.stream()
                .filter(component -> "application/pdf".equalsIgnoreCase(component.mediaType))
                .findFirst()
                .orElse(null);
        byte[] content;
        if (embeddedPdf != null) {
            content = content(embeddedPdf);
        } else {
            StringBuilder text = new StringBuilder();
            DocumentMetadata metadata = fromJson(version.metadataSnapshot, DocumentMetadata.class);
            text.append(metadata.title()).append('\n')
                    .append(metadata.description()).append('\n')
                    .append("Version ").append(version.versionLabel).append('\n');
            components.stream()
                    .filter(component -> "report".equals(component.componentType))
                    .findFirst()
                    .ifPresent(component -> text.append('\n').append(new String(content(component), UTF_8)));
            content = minimalPdf(text.toString());
        }
        return new ArchivePayload(
                content,
                "application/pdf",
                downloadName(version, "pdf"));
    }

    public void archiveDocument(UUID documentId) {
        DocumentRecord document = lockDocument(documentId);
        document.deletedAt = LocalDateTime.now();
        document.updatedAt = document.deletedAt;
    }

    public void deleteDocumentPermanently(UUID documentId) {
        DocumentRecord document = store.state().records.get(documentId);
        if (document == null) {
            throw notFound("DOCUMENT_NOT_FOUND", "Document not found: " + documentId);
        }
        var state = store.state();
        Set<UUID> versionIds = state.documentVersions.values().stream()
                .filter(version -> version.document.id.equals(documentId))
                .map(version -> version.id)
                .collect(java.util.stream.Collectors.toSet());
        state.components.values().removeIf(component -> versionIds.contains(component.version.id));
        state.documentVersions.values().removeIf(version -> versionIds.contains(version.id));
        state.drafts.values().removeIf(draft -> draft.document.id.equals(documentId));
        state.operations.values().removeIf(operation -> operation.document.id.equals(documentId));
        state.records.remove(documentId);

        Set<String> legacyNames = state.documents.keySet().stream()
                .filter(name -> LegacyDocumentMigrationService.baseName(name).equals(document.name))
                .collect(java.util.stream.Collectors.toSet());
        state.versions.values().removeIf(version -> legacyNames.contains(version.document.documentName));
        legacyNames.forEach(state.documents::remove);
    }

    private DocumentVersion persistVersion(
            DocumentRecord document,
            String description,
            DocumentMetadata metadata,
            List<ComponentData> components,
            UUID parentVersionId,
            UUID restoredFromVersionId,
            String provenance,
            String actor) {
        long sequence = nextSequence(document);
        DocumentVersion version = new DocumentVersion();
        version.document = document;
        version.sequence = sequence;
        version.versionLabel = "0." + sequence;
        version.description = description;
        version.parentVersionId = parentVersionId;
        version.restoredFromVersionId = restoredFromVersionId;
        version.metadataSnapshot = json(metadata);
        version.manifestSha256 = sha256(json(componentManifest(components)));
        version.sizeBytes = components.stream().mapToLong(ComponentData::size).sum();
        version.completenessStatus = "complete";
        version.provenance = provenance;
        version.createdBy = actor(actor);
        store.add(version);

        for (ComponentData component : components) {
            DocumentVersionComponent entity = new DocumentVersionComponent();
            entity.version = version;
            entity.componentType = component.type();
            entity.logicalPath = component.path();
            entity.ordinal = component.ordinal();
            entity.mediaType = component.mediaType();
            entity.contentText = component.contentText();
            entity.contentBytes = component.contentBytes();
            entity.sha256 = component.sha256();
            entity.sizeBytes = component.size();
            entity.metadata = component.metadata();
            store.add(entity);
        }
        return version;
    }

    private List<ComponentData> validateComponents(
            List<VersionComponentRequest> requests, boolean requireReport) {
        if (requests == null || requests.isEmpty()) {
            if (requireReport) {
                throw incomplete("INCOMPLETE_VERSION", "A complete version requires a report component");
            }
            return List.of();
        }
        List<ComponentData> result = new ArrayList<>();
        Set<String> paths = new java.util.HashSet<>();
        long reports = 0;
        for (VersionComponentRequest request : requests) {
            if (request == null || request.type() == null
                    || !COMPONENT_TYPES.contains(request.type().toLowerCase(Locale.ROOT))) {
                throw invalid("INVALID_MANIFEST", "component type must be report, appendix or asset");
            }
            String type = request.type().toLowerCase(Locale.ROOT);
            if (!hasComponentContent(request) && !"report".equals(type)) {
                continue;
            }
            String path = validatePath(request.path());
            if (!paths.add(path)) {
                throw invalid("INVALID_MANIFEST", "Duplicate component path: " + path);
            }
            if (isBlank(request.mediaType()) || !request.mediaType().matches(
                    "[A-Za-z0-9!#$&^_.+\\-]+/[A-Za-z0-9!#$&^_.+\\-]+")) {
                throw invalid("INVALID_MANIFEST", "Invalid media type for " + path);
            }
            int ordinal = request.ordinal() == null ? result.size() : request.ordinal();
            if (ordinal < 0) {
                throw invalid("INVALID_MANIFEST", "Component ordinal cannot be negative");
            }
            packageContentStore.validateNamespace(request.metadata());
            DecodedContent decoded = decode(request);
            if ("report".equals(type) && decoded.bytes().length == 0) {
                throw incomplete("INCOMPLETE_VERSION", "Report content cannot be empty");
            }
            String actualChecksum = sha256(decoded.bytes());
            if (!isBlank(request.sha256())) {
                if (request.sha256().length() != CHECKSUM_LENGTH
                        || !request.sha256().matches("[0-9a-fA-F]+")
                        || !actualChecksum.equalsIgnoreCase(request.sha256())) {
                    throw new DocumentApiException(422, "CHECKSUM_MISMATCH",
                            "Checksum mismatch for " + path);
                }
            }
            if ("report".equals(type)) {
                reports++;
            }
            String metadata = isBlank(request.metadata()) ? "{}" : request.metadata();
            result.add(new ComponentData(
                    type,
                    path,
                    ordinal,
                    request.mediaType(),
                    decoded.text(),
                    decoded.binary(),
                    actualChecksum,
                    decoded.bytes().length,
                    metadata));
        }
        if (requireReport && reports != 1) {
            throw incomplete("INCOMPLETE_VERSION", "A complete version requires exactly one report component");
        }
        result.sort(Comparator.comparingInt(ComponentData::ordinal)
                .thenComparing(ComponentData::type)
                .thenComparing(ComponentData::path));
        return result;
    }

    private DraftRequest validateDraft(DraftRequest request) {
        if (request == null) {
            throw invalid("INVALID_MANIFEST", "draft is required");
        }
        DocumentMetadata metadata = validateMetadata(request.metadata());
        String description = isBlank(request.description()) ? metadata.description() : request.description();
        List<VersionComponentRequest> components = validateDraftComponents(request.components());
        return new DraftRequest(description, metadata, components, request.expectedCurrentVersionId());
    }

    private DocumentMetadata validateMetadata(DocumentMetadata metadata) {
        if (metadata == null) {
            throw invalid("INVALID_MANIFEST",
                    "title, description, projectManager, customer and at least one author are required");
        }
        CustomerSnapshot customer = metadata.customer();
        if (customer == null) {
            customer = new CustomerSnapshot(metadata.costumer(),
                    metadata.costumersListIds() == null ? List.of() : metadata.costumersListIds());
        }
        List<DocumentVersionContracts.AuthorSnapshot> authors = metadata.authors();
        if (authors == null || authors.isEmpty()) {
            authors = (metadata.authorIds() == null ? List.<UUID>of() : metadata.authorIds()).stream()
                    .map(id -> store.state().authors.get(id))
                    .filter(Objects::nonNull)
                    .map(author -> new DocumentVersionContracts.AuthorSnapshot(
                            author.id, author.name, author.position, author.email))
                    .toList();
        }
        DocumentMetadata normalized = new DocumentMetadata(
                metadata.title(),
                metadata.description(),
                metadata.projectManager(),
                customer,
                authors,
                metadata.locale(),
                metadata.status(),
                metadata.provenance(),
                metadata.metadataHistoricallyReliable());
        if (isBlank(normalized.title()) || isBlank(normalized.description())
                || isBlank(normalized.projectManager()) || isBlank(customer.displayName())
                || authors.isEmpty()) {
            throw invalid("INVALID_MANIFEST",
                    "title, description, projectManager, customer and at least one author are required");
        }
        return normalized;
    }

    private List<VersionComponentRequest> validateDraftComponents(
            List<VersionComponentRequest> requests) {
        if (requests == null) {
            return List.of();
        }
        Set<String> paths = new java.util.HashSet<>();
        List<VersionComponentRequest> result = new ArrayList<>();
        for (VersionComponentRequest request : requests) {
            if (request == null || isBlank(request.type())
                    || !COMPONENT_TYPES.contains(request.type().toLowerCase(Locale.ROOT))) {
                throw invalid("INVALID_MANIFEST", "component type must be report, appendix or asset");
            }
            String path = validatePath(request.path());
            if (!paths.add(path)) {
                throw invalid("INVALID_MANIFEST", "Duplicate component path: " + path);
            }
            if (!isBlank(request.mediaType()) && !request.mediaType().matches(
                    "[A-Za-z0-9!#$&^_.+\\-]+/[A-Za-z0-9!#$&^_.+\\-]+")) {
                throw invalid("INVALID_MANIFEST", "Invalid media type for " + path);
            }
            if (request.ordinal() != null && request.ordinal() < 0) {
                throw invalid("INVALID_MANIFEST", "Component ordinal cannot be negative");
            }
            if (request.content() != null && request.contentBase64() != null) {
                throw invalid("INVALID_MANIFEST", "Component cannot contain both content and contentBase64");
            }
            result.add(new VersionComponentRequest(
                    request.type().toLowerCase(Locale.ROOT),
                    path,
                    request.ordinal(),
                    request.mediaType(),
                    request.content(),
                    request.contentBase64(),
                    request.sha256(),
                    request.uploadId(),
                    request.metadata()));
        }
        return result;
    }

    private boolean hasComponentContent(VersionComponentRequest request) {
        return request.content() != null || request.contentBase64() != null || !isBlank(request.uploadId());
    }

    private String validatePath(String value) {
        if (isBlank(value) || value.contains("\\") || value.startsWith("/")) {
            throw invalid("INVALID_MANIFEST", "Component path must be a relative logical path");
        }
        try {
            Path path = Path.of(value).normalize();
            if (path.toString().isBlank() || path.startsWith("..") || value.contains("/../")
                    || value.equals("..") || value.endsWith("/..")) {
                throw invalid("INVALID_MANIFEST", "Component path cannot traverse directories");
            }
        } catch (InvalidPathException exception) {
            throw invalid("INVALID_MANIFEST", "Invalid component path");
        }
        return value;
    }

    private DecodedContent decode(VersionComponentRequest request) {
        if (request.content() != null && request.contentBase64() != null) {
            throw invalid("INVALID_MANIFEST", "Component cannot contain both content and contentBase64");
        }
        byte[] bytes;
        if (request.content() != null) {
            bytes = request.content().getBytes(UTF_8);
            if (isTextMediaType(request.mediaType())) {
                return new DecodedContent(request.content(), null, bytes);
            }
        } else if (request.contentBase64() != null) {
            try {
                bytes = Base64.getDecoder().decode(request.contentBase64());
            } catch (IllegalArgumentException exception) {
                throw invalid("INVALID_MANIFEST", "Invalid Base64 component content");
            }
        } else if (!isBlank(request.uploadId())) {
            bytes = packageContentStore.read(request);
        } else {
            throw incomplete("INCOMPLETE_VERSION", "Component content is required");
        }
        return new DecodedContent(null, bytes, bytes);
    }

    private DocumentVersionResponse replay(
            DocumentRecord document, String idempotencyKey, String operationType, String payloadHash) {
        DocumentVersionOperation operation = store.state().operations.values().stream()
                .filter(item -> item.document == document && item.idempotencyKey.equals(idempotencyKey))
                .findFirst().orElse(null);
        if (operation == null) {
            return null;
        }
        if (!operation.operationType.equals(operationType) || !operation.requestSha256.equals(payloadHash)) {
            throw conflict("IDEMPOTENCY_CONFLICT", "Idempotency key is already associated with another payload");
        }
        return versionResponse(requiredVersion(document, operation.versionId));
    }

    private void persistOperation(
            DocumentRecord document,
            String idempotencyKey,
            String operationType,
            String payloadHash,
            UUID versionId) {
        DocumentVersionOperation operation = new DocumentVersionOperation();
        operation.document = document;
        operation.idempotencyKey = idempotencyKey;
        operation.operationType = operationType;
        operation.requestSha256 = payloadHash;
        operation.versionId = versionId;
        store.add(operation);
    }

    private void ensureExpectedVersion(DocumentRecord document, UUID expectedCurrentVersionId) {
        if (!Objects.equals(document.currentVersionId, expectedCurrentVersionId)) {
            throw conflict("VERSION_CONFLICT", "Expected current version does not match the document state");
        }
    }

    private long nextSequence(DocumentRecord document) {
        return store.state().documentVersions.values().stream()
                .filter(version -> version.document == document)
                .mapToLong(version -> version.sequence).max().orElse(0) + 1;
    }

    private DocumentVersion requiredVersion(DocumentRecord document, UUID versionId) {
        DocumentVersion version = store.state().documentVersions.get(versionId);
        if (version == null || version.document != document) {
            throw notFound("VERSION_NOT_FOUND", "Version not found: " + versionId);
        }
        return version;
    }

    private DocumentRecord lockDocument(UUID documentId) {
        DocumentRecord document = store.state().records.get(documentId);
        if (document == null || document.deletedAt != null) {
            throw notFound("DOCUMENT_NOT_FOUND", "Document not found: " + documentId);
        }
        return document;
    }

    private DocumentRecord requiredDocument(UUID documentId) {
        DocumentRecord document = store.state().records.get(documentId);
        if (document == null || document.deletedAt != null) {
            throw notFound("DOCUMENT_NOT_FOUND", "Document not found: " + documentId);
        }
        return document;
    }

    private DocumentRecord requiredStoredDocument(UUID documentId) {
        DocumentRecord document = store.state().records.get(documentId);
        if (document == null) {
            throw notFound("DOCUMENT_NOT_FOUND", "Document not found: " + documentId);
        }
        return document;
    }

    private DocumentRecord requiredDocumentByName(String name) {
        DocumentRecord document = store.state().records.values().stream()
                .filter(item -> item.name.equals(name) && item.deletedAt == null).findFirst().orElse(null);
        if (document == null) {
            throw notFound("DOCUMENT_NOT_FOUND", "Document not found: " + name);
        }
        return document;
    }

    private VersionedDocumentResponse documentResponse(DocumentRecord document) {
        DocumentDraft draft = draft(document);
        return new VersionedDocumentResponse(
                document.id,
                document.name,
                document.name,
                document.title,
                document.description,
                document.projectManager,
                document.locale,
                document.currentVersionId,
                draft == null ? null : draft.id,
                draft == null ? null : draftResponse(draft),
                document.createdAt,
                document.updatedAt,
                document.deletedAt);
    }

    private DraftResponse draftResponse(DocumentDraft draft) {
        DraftRequest request = fromJson(draft.payload, DraftRequest.class);
        return new DraftResponse(
                draft.id,
                draft.document.id,
                draft.expectedCurrentVersionId,
                request,
                draft.updatedBy,
                draft.updatedAt,
                draftEtag(draft),
                draft.expectedCurrentVersionId,
                request.components());
    }

    private DocumentVersionResponse versionResponse(DocumentVersion version) {
        return new DocumentVersionResponse(
                version.id,
                version.document.id,
                version.sequence,
                version.versionLabel,
                version.parentVersionId,
                version.restoredFromVersionId,
                version.description,
                fromJson(version.metadataSnapshot, DocumentMetadata.class),
                version.manifestSha256,
                version.sizeBytes,
                version.completenessStatus,
                version.provenance,
                Objects.equals(version.id, version.document.currentVersionId),
                version.createdAt,
                version.createdBy,
                versionEtag(version),
                componentResponses(version));
    }

    private List<ManifestComponentResponse> componentResponses(DocumentVersion version) {
        return components(version).stream().map(this::componentResponse).toList();
    }

    private ManifestComponentResponse componentResponse(DocumentVersionComponent component) {
        return new ManifestComponentResponse(
                component.componentType,
                component.logicalPath,
                component.ordinal,
                component.mediaType,
                component.sizeBytes,
                component.sha256,
                component.contentText != null ? "database-text" : "database-binary",
                component.metadata);
    }

    private List<DocumentVersionComponent> components(DocumentVersion version) {
        return store.state().components.values().stream().filter(component -> component.version == version)
                .sorted(Comparator.comparingInt((DocumentVersionComponent component) -> component.ordinal)
                        .thenComparing(component -> component.componentType)
                        .thenComparing(component -> component.logicalPath)).toList();
    }

    private Map<String, DocumentVersionComponent> indexedComponents(DocumentVersion version) {
        Map<String, DocumentVersionComponent> indexed = new LinkedHashMap<>();
        components(version).forEach(component -> indexed.put(component.logicalPath, component));
        return indexed;
    }

    private ComponentDifference difference(
            String path,
            DocumentVersionComponent left,
            DocumentVersionComponent right) {
        if (left != null && right != null && left.sha256.equals(right.sha256)
                && left.mediaType.equals(right.mediaType)) {
            return null;
        }
        String operation = left == null ? "added" : right == null ? "removed" : "changed";
        return new ComponentDifference(
                path,
                operation,
                left == null ? null : componentResponse(left),
                right == null ? null : componentResponse(right));
    }

    private List<Map<String, Object>> componentManifest(List<ComponentData> components) {
        List<Map<String, Object>> manifest = new ArrayList<>();
        for (ComponentData component : components) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("type", component.type());
            entry.put("path", component.path());
            entry.put("ordinal", component.ordinal());
            entry.put("mediaType", component.mediaType());
            entry.put("sizeBytes", component.size());
            entry.put("sha256", component.sha256());
            manifest.add(entry);
        }
        return manifest;
    }

    private void verifyManifest(DocumentVersion version) {
        List<ComponentData> current = components(version).stream().map(this::componentData).toList();
        String expected = sha256(json(componentManifest(current)));
        if (!expected.equals(version.manifestSha256)
                || current.stream().anyMatch(component -> !sha256(componentBytes(component)).equals(component.sha256()))) {
            throw incomplete("CHECKSUM_MISMATCH", "Stored version does not match its manifest");
        }
    }

    private ComponentData componentData(DocumentVersionComponent component) {
        return new ComponentData(
                component.componentType,
                component.logicalPath,
                component.ordinal,
                component.mediaType,
                component.contentText,
                component.contentBytes,
                component.sha256,
                component.sizeBytes,
                component.metadata);
    }

    private byte[] componentBytes(ComponentData component) {
        return component.contentText() != null
                ? component.contentText().getBytes(UTF_8)
                : component.contentBytes();
    }

    private byte[] content(DocumentVersionComponent component) {
        return component.contentText != null
                ? component.contentText.getBytes(UTF_8)
                : component.contentBytes;
    }

    private void updateDocumentSnapshot(DocumentRecord document, DocumentMetadata metadata) {
        document.title = metadata.title();
        document.description = metadata.description();
        document.projectManager = metadata.projectManager();
        document.locale = metadata.locale();
        document.updatedAt = LocalDateTime.now();
    }

    private DocumentMetadata canonicalMetadata(DocumentRequest request) {
        if (request.metadata() != null) {
            return request.metadata();
        }
        List<com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.AuthorSnapshot> authors = List.of();
        if (request.authorId() != null) {
            Author author = store.state().authors.get(request.authorId());
            if (author != null) {
                authors = List.of(new com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.AuthorSnapshot(
                        author.id, author.name, author.position, author.email));
            }
        }
        List<UUID> customerReferences = request.costumersListId() == null
                ? List.of()
                : List.of(request.costumersListId());
        return new DocumentMetadata(
                request.title(),
                request.description(),
                request.projectManager(),
                new CustomerSnapshot(request.costumer(), customerReferences),
                authors,
                request.locale(),
                "draft",
                "created",
                true);
    }

    private String canonicalName(DocumentRequest request) {
        if (!isBlank(request.alias())) {
            return request.alias();
        }
        return !isBlank(request.name()) ? request.name() : request.documentName();
    }

    private DocumentDraft persistDraft(DocumentRecord document, DraftRequest draft, String actor) {
        DocumentDraft entity = new DocumentDraft();
        entity.document = document;
        entity.payload = json(draft);
        entity.expectedCurrentVersionId = draft.expectedCurrentVersionId();
        entity.updatedBy = actor(actor);
        store.add(entity);
        return entity;
    }

    private DocumentDraft draft(DocumentRecord document) {
        return store.state().drafts.values().stream().filter(item -> item.document == document).findFirst().orElse(null);
    }

    private String draftEtag(DocumentDraft draft) {
        return sha256(draft.payload);
    }

    private String versionEtag(DocumentVersion version) {
        return "\"" + version.manifestSha256 + "\"";
    }

    private String normalizeEtag(String etag) {
        return etag.replace("W/", "").replace("\"", "");
    }

    private byte[] minimalPdf(String text) {
        String escaped = text.replace("\\", "\\\\")
                .replace("(", "\\(")
                .replace(")", "\\)")
                .replace("\r", "")
                .replace("\n", "\\n");
        String contentStream = "BT /F1 10 Tf 40 800 Td (" + escaped + ") Tj ET";
        String[] objects = {
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] "
                        + "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
                "<< /Length " + contentStream.getBytes(UTF_8).length + " >>\nstream\n"
                        + contentStream + "\nendstream"
        };
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            output.write("%PDF-1.4\n".getBytes(UTF_8));
            List<Integer> offsets = new ArrayList<>();
            for (int index = 0; index < objects.length; index++) {
                offsets.add(output.size());
                output.write((index + 1 + " 0 obj\n" + objects[index] + "\nendobj\n").getBytes(UTF_8));
            }
            int xref = output.size();
            output.write(("xref\n0 " + (objects.length + 1) + "\n0000000000 65535 f \n").getBytes(UTF_8));
            for (int offset : offsets) {
                output.write(String.format(Locale.ROOT, "%010d 00000 n %n", offset).getBytes(UTF_8));
            }
            output.write(("trailer\n<< /Size " + (objects.length + 1) + " /Root 1 0 R >>\n"
                    + "startxref\n" + xref + "\n%%EOF\n").getBytes(UTF_8));
        } catch (IOException exception) {
            throw unavailable("CONTENT_STORE_UNAVAILABLE", "PDF could not be generated");
        }
        return output.toByteArray();
    }

    private String downloadName(DocumentVersion version, String extension) {
        String raw = version.document.name + "-" + version.versionLabel;
        return raw.replaceAll("[^A-Za-z0-9._-]", "_") + "." + extension;
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw invalid("INVALID_MANIFEST", "Payload cannot be serialized");
        }
    }

    private <T> T fromJson(String value, Class<T> type) {
        try {
            return objectMapper.readValue(value, type);
        } catch (JsonProcessingException exception) {
            throw unavailable("CONTENT_STORE_UNAVAILABLE", "Stored document data cannot be read");
        }
    }

    private String sha256(String value) {
        return sha256(value.getBytes(UTF_8));
    }

    private String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void requireIdempotencyKey(String key) {
        if (isBlank(key)) {
            throw invalid("IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key is required");
        }
    }

    private boolean isTextMediaType(String mediaType) {
        return mediaType != null && (mediaType.startsWith("text/")
                || mediaType.contains("json") || mediaType.contains("xml") || mediaType.contains("yaml"));
    }

    private String actor(String actor) {
        return isBlank(actor) ? "system" : actor;
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private DocumentApiException invalid(String code, String message) {
        return new DocumentApiException(400, code, message);
    }

    private DocumentApiException incomplete(String code, String message) {
        return new DocumentApiException(422, code, message);
    }

    private DocumentApiException conflict(String code, String message) {
        return new DocumentApiException(409, code, message);
    }

    private DocumentApiException notFound(String code, String message) {
        return new DocumentApiException(404, code, message);
    }

    private DocumentApiException unavailable(String code, String message) {
        return new DocumentApiException(503, code, message);
    }

    public record ArchivePayload(byte[] content, String mediaType, String fileName) {
    }

    private record ComponentData(
            String type,
            String path,
            int ordinal,
            String mediaType,
            String contentText,
            byte[] contentBytes,
            String sha256,
            long size,
            String metadata) {
    }

    private record DecodedContent(String text, byte[] binary, byte[] bytes) {
    }
}
