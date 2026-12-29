package com.shiftwise.ai.kubeoptix.documents;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.Comparator;

import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/versions")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@StorageTransaction
public class VersionsResource {

    private static final BigDecimal VERSION_STEP = new BigDecimal("0.1");

    @Inject
    DocumentStore store;

    @GET
    public List<VersionResponse> list() {
        return store.state().versions.values().stream().map(VersionResponse::from).toList();
    }

    @GET
    @Path("/{id}")
    public VersionResponse get(UUID id) {
        return VersionResponse.from(requiredVersion(id));
    }

    @POST
    public Response create(VersionRequest request) {
        validate(request);
        Document document = requiredDocument(request.documentName());
        Version latest = latestVersion(document);

        // No changes on any screen field since the last version: reuse it instead of duplicating.
        if (latest != null && sameContent(latest, request)) {
            return Response.ok(VersionResponse.from(latest)).build();
        }

        Version version = new Version();
        version.description = request.description();
        version.markdownContent = request.markdownContent();
        version.document = document;
        version.versionNumber = nextVersionNumber(latest);
        store.add(version);
        return Response.created(URI.create("/versions/" + version.id)).entity(VersionResponse.from(version)).build();
    }

    @PUT
    @Path("/{id}")
    public VersionResponse update(UUID id, VersionRequest request) {
        requiredVersion(id);
        throw new DocumentApiException(
                405, "VERSION_IMMUTABLE", "Published versions cannot be updated; publish a new version instead");
    }

    @DELETE
    @Path("/{id}")
    public Response delete(UUID id) {
        requiredVersion(id);
        throw new DocumentApiException(
                405, "VERSION_IMMUTABLE", "Published versions cannot be deleted; archive the document instead");
    }

    private Version requiredVersion(UUID id) {
        Version version = store.state().versions.get(id);
        if (version == null) {
            throw new NotFoundException("Version not found: " + id);
        }
        return version;
    }

    private static void validate(VersionRequest request) {
        if (request == null || request.description() == null || request.description().isBlank()
                || request.documentName() == null || request.documentName().isBlank()) {
            throw new BadRequestException("description and documentName are required");
        }
    }

    private Document requiredDocument(String documentName) {
        Document document = store.state().documents.get(documentName);
        if (document == null || document.deletedAt != null) {
            throw new NotFoundException("Document not found: " + documentName);
        }
        return document;
    }

    private Version latestVersion(Document document) {
        return store.state().versions.values().stream().filter(version -> version.document == document)
                .max(Comparator.comparing(version -> version.createdAt)).orElse(null);
    }

    private static boolean sameContent(Version latest, VersionRequest request) {
        return Objects.equals(latest.description, request.description())
                && Objects.equals(latest.markdownContent, request.markdownContent());
    }

    private static String nextVersionNumber(Version latest) {
        if (latest == null) {
            return "0.1";
        }
        try {
            BigDecimal current = new BigDecimal(latest.versionNumber);
            return current.add(VERSION_STEP).setScale(1, RoundingMode.HALF_UP).toPlainString();
        } catch (NumberFormatException e) {
            // Non-numeric version numbers (legacy data) get a numeric suffix appended instead.
            return latest.versionNumber + ".1";
        }
    }
}