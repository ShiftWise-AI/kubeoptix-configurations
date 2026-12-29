package com.shiftwise.ai.kubeoptix.documents;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses;

import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.CompareRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DocumentVersionResponse;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DraftRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DraftResponse;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.ManifestResponse;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.PublishVersionRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.RestoreVersionRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.VersionComparisonResponse;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionService.ArchivePayload;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/documents/{documentId}")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@StorageTransaction
public class DocumentVersionsResource {

    @Inject
    DocumentVersionService service;

    @PUT
    @Path("/draft")
    @Operation(summary = "Create or replace a document draft")
    @APIResponses({
            @APIResponse(responseCode = "200", description = "Draft saved"),
            @APIResponse(responseCode = "412", description = "The draft changed since it was read")
    })
    public Response putDraft(
            @PathParam("documentId") UUID documentId,
            DraftRequest request,
            @HeaderParam(HttpHeaders.IF_MATCH) String ifMatch,
            @HeaderParam("X-Kubeoptix-Actor") String actor) {
        DraftResponse response = service.putDraft(documentId, request, ifMatch, actor);
        return Response.ok(response)
                .tag(response.etag())
                .header(HttpHeaders.LOCATION, "/documents/" + documentId + "/draft")
                .build();
    }

    @GET
    @Path("/draft")
    @Operation(summary = "Get the mutable document draft")
    public Response getDraft(@PathParam("documentId") UUID documentId) {
        DraftResponse response = service.getDraft(documentId);
        return Response.ok(response).tag(response.etag()).build();
    }

    @DELETE
    @Path("/draft")
    @Operation(summary = "Discard the mutable document draft")
    public Response discardDraft(
            @PathParam("documentId") UUID documentId,
            @HeaderParam(HttpHeaders.IF_MATCH) String ifMatch) {
        service.discardDraft(documentId, ifMatch);
        return Response.noContent().build();
    }

    @POST
    @Path("/versions")
    @Operation(summary = "Atomically publish an immutable document version")
    @APIResponses({
            @APIResponse(responseCode = "201", description = "Version published"),
            @APIResponse(responseCode = "400", description = "INVALID_MANIFEST"),
            @APIResponse(responseCode = "409", description = "VERSION_CONFLICT or IDEMPOTENCY_CONFLICT"),
            @APIResponse(responseCode = "422", description = "INCOMPLETE_VERSION or CHECKSUM_MISMATCH"),
            @APIResponse(responseCode = "503", description = "CONTENT_STORE_UNAVAILABLE")
    })
    public Response publish(
            @PathParam("documentId") UUID documentId,
            PublishVersionRequest request,
            @HeaderParam("Idempotency-Key") String idempotencyKey,
            @HeaderParam("X-Kubeoptix-Actor") String actor) {
        DocumentVersionResponse response = service.publish(documentId, request, idempotencyKey, actor);
        return Response.created(versionLocation(documentId, response.id()))
                .tag(response.etag())
                .entity(response)
                .build();
    }

    @GET
    @Path("/versions")
    @Operation(summary = "List immutable document versions")
    public List<DocumentVersionResponse> listVersions(@PathParam("documentId") UUID documentId) {
        return service.listVersions(documentId);
    }

    @GET
    @Path("/versions/{versionId}")
    @Operation(summary = "Get an immutable document version")
    public Response getVersion(
            @PathParam("documentId") UUID documentId,
            @PathParam("versionId") UUID versionId) {
        DocumentVersionResponse response = service.getVersion(documentId, versionId);
        return Response.ok(response).tag(response.etag()).build();
    }

    @GET
    @Path("/versions/{versionId}/manifest")
    @Operation(summary = "Get and verify an immutable version manifest")
    public ManifestResponse manifest(
            @PathParam("documentId") UUID documentId,
            @PathParam("versionId") UUID versionId) {
        return service.getManifest(documentId, versionId);
    }

    @POST
    @Path("/versions/{versionId}/compare")
    @StorageTransaction(readOnly = true)
    @Operation(summary = "Compare immutable document versions")
    public VersionComparisonResponse compare(
            @PathParam("documentId") UUID documentId,
            @PathParam("versionId") UUID versionId,
            CompareRequest request) {
        return service.compare(documentId, versionId, request);
    }

    @POST
    @Path("/versions/{versionId}/restore")
    @Operation(summary = "Restore a complete version as a new immutable version")
    @APIResponses({
            @APIResponse(responseCode = "201", description = "Restored version"),
            @APIResponse(responseCode = "409", description = "VERSION_CONFLICT or IDEMPOTENCY_CONFLICT"),
            @APIResponse(responseCode = "412", description = "DRAFT_CHANGED"),
            @APIResponse(responseCode = "422", description = "INCOMPLETE_VERSION"),
            @APIResponse(responseCode = "503", description = "CONTENT_STORE_UNAVAILABLE")
    })
    public Response restore(
            @PathParam("documentId") UUID documentId,
            @PathParam("versionId") UUID versionId,
            RestoreVersionRequest request,
            @HeaderParam("Idempotency-Key") String idempotencyKey,
            @HeaderParam("X-Kubeoptix-Actor") String actor) {
        DocumentVersionResponse response = service.restore(
                documentId, versionId, request, idempotencyKey, actor);
        return Response.created(versionLocation(documentId, response.id()))
                .tag(response.etag())
                .entity(response)
                .build();
    }

    @GET
    @Path("/versions/{versionId}/archive")
    @Produces(MediaType.APPLICATION_OCTET_STREAM)
    @Operation(summary = "Export a version-specific ZIP archive")
    public Response archive(
            @PathParam("documentId") UUID documentId,
            @PathParam("versionId") UUID versionId) {
        ArchivePayload archive = service.archive(documentId, versionId);
        return download(archive, "attachment");
    }

    @GET
    @Path("/versions/{versionId}/pdf")
    @Produces("application/pdf")
    @Operation(summary = "Export a version-specific PDF")
    public Response pdf(
            @PathParam("documentId") UUID documentId,
            @PathParam("versionId") UUID versionId) {
        ArchivePayload pdf = service.pdf(documentId, versionId);
        return download(pdf, "attachment");
    }

    private static URI versionLocation(UUID documentId, UUID versionId) {
        return URI.create("/documents/" + documentId + "/versions/" + versionId);
    }

    private static Response download(ArchivePayload payload, String disposition) {
        return Response.ok(payload.content(), payload.mediaType())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        disposition + "; filename=\"" + payload.fileName() + "\"")
                .build();
    }
}
