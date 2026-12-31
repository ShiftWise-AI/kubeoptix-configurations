package com.shiftwise.ai.kubeoptix.documents;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.parameters.Parameter;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

import jakarta.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

@Path("/documents")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@StorageTransaction
public class DocumentsResource {

    @Inject
    DocumentVersionService versionService;

    @Inject
    DocumentStore store;

    @GET
    public List<Object> list() {
        List<Object> documents = new ArrayList<>(versionService.listDocuments());
        store.state().documents.values().stream().filter(document -> document.deletedAt == null)
                .map(DocumentResponse::from)
                .forEach(documents::add);
        return documents;
    }

    @GET
    @Path("/{documentName}")
    public Object get(String documentName) {
        if (isUuid(documentName)) {
            return versionService.getDocument(UUID.fromString(documentName));
        }
        return DocumentResponse.from(requiredDocument(documentName));
    }

    @GET
    @Path("/by-name/{documentName}")
    public Object getByName(String documentName) {
        try {
            return versionService.getDocumentByName(documentName);
        } catch (DocumentApiException exception) {
            if (exception.status() != 404) {
                throw exception;
            }
            return DocumentResponse.from(requiredDocument(documentName));
        }
    }

    @POST
    public Response create(DocumentRequest request) {
        if (isVersionedRequest(request)) {
            var document = versionService.create(request, "system");
            return Response.created(URI.create("/documents/" + document.id()))
                    .entity(document)
                    .build();
        }
        validate(request, true);
        if (store.state().documents.containsKey(request.documentName())) {
            throw new BadRequestException("documentName already exists: " + request.documentName());
        }
        Document document = new Document();
        document.documentName = request.documentName();
        apply(request, document);
        store.add(document);
        return Response.created(URI.create("/documents/" + document.documentName))
                .entity(DocumentResponse.from(document))
                .build();
    }

    @PUT
    @Path("/{documentName}")
    public DocumentResponse update(String documentName, DocumentRequest request) {
        validate(request, false);
        Document document = requiredDocument(documentName);
        apply(request, document);
        return DocumentResponse.from(document);
    }

    @DELETE
    @Path("/{documentName}")
    @Operation(summary = "Archive a document", description = "Soft deletes the active document while preserving its history.")
    @APIResponse(responseCode = "204", description = "Document was archived.")
    @APIResponse(responseCode = "404", description = "Document was not found.")
    public Response delete(
            @Parameter(description = "Unique document name used as the deletion key.", example = "monthly-cost-report")
            @PathParam("documentName") String documentName) {
        if (isUuid(documentName)) {
            versionService.archiveDocument(UUID.fromString(documentName));
            return Response.noContent().build();
        }
        Document document = requiredDocument(documentName);
        document.deletedAt = java.time.LocalDateTime.now();
        return Response.noContent().build();
    }

    @DELETE
    @Path("/{documentName}/permanent")
    @Operation(summary = "Permanently delete a document and its versions")
    @APIResponse(responseCode = "204", description = "Document and its versions were permanently deleted.")
    @APIResponse(responseCode = "404", description = "Document was not found.")
    public Response deletePermanently(@PathParam("documentName") String documentName) {
        if (isUuid(documentName)) {
            versionService.deleteDocumentPermanently(UUID.fromString(documentName));
        } else {
            Document document = store.state().documents.get(documentName);
            if (document == null) {
                throw new NotFoundException("Document not found: " + documentName);
            }
            store.state().versions.values().removeIf(version -> version.document.documentName.equals(documentName));
            store.state().documents.remove(documentName);
        }
        return Response.noContent().build();
    }

    private Document requiredDocument(String documentName) {
        Document document = store.state().documents.get(documentName);
        if (document == null || document.deletedAt != null) {
            throw new NotFoundException("Document not found: " + documentName);
        }
        return document;
    }

    private static void validate(DocumentRequest request, boolean requireName) {
        if (request == null || (requireName && isBlank(request.documentName())) || isBlank(request.title())
                || isBlank(request.projectManager()) || isBlank(request.costumer()) || request.authorId() == null
                || request.costumersListId() == null) {
            throw new BadRequestException("documentName, title, projectManager, costumer, authorId and costumersListId are required");
        }
    }

    private void apply(DocumentRequest request, Document document) {
        document.title = request.title();
        document.projectManager = request.projectManager();
        document.costumer = request.costumer();
        document.author = requiredAuthor(request.authorId());
        document.customer = requiredCustomer(request.costumersListId());
    }

    private Author requiredAuthor(java.util.UUID id) {
        Author author = store.state().authors.get(id);
        if (author == null) {
            throw new NotFoundException("Author not found: " + id);
        }
        return author;
    }

    private Customer requiredCustomer(java.util.UUID id) {
        Customer customer = store.state().customers.get(id);
        if (customer == null) {
            throw new NotFoundException("Customer not found: " + id);
        }
        return customer;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static boolean isVersionedRequest(DocumentRequest request) {
        return request != null && (!isBlank(request.name()) || !isBlank(request.alias())
                || !isBlank(request.description())
                || !isBlank(request.locale()) || request.metadata() != null || request.draft() != null);
    }

    private static boolean isUuid(String value) {
        try {
            UUID.fromString(value);
            return true;
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }
}