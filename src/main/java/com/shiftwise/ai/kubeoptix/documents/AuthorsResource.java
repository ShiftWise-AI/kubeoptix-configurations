package com.shiftwise.ai.kubeoptix.documents;

import java.net.URI;
import java.util.List;
import java.util.UUID;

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

@Path("/authors")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@StorageTransaction
public class AuthorsResource {

    @Inject
    DocumentStore store;

    @GET
    public List<PersonResponse> list() {
        return store.state().authors.values().stream().map(PersonResponse::from).toList();
    }

    @GET
    @Path("/{id}")
    public PersonResponse get(UUID id) {
        return PersonResponse.from(requiredAuthor(id));
    }

    @POST
    public Response create(PersonRequest request) {
        Author author = new Author();
        apply(request, author);
        store.add(author);
        return Response.created(URI.create("/authors/" + author.id)).entity(PersonResponse.from(author)).build();
    }

    @PUT
    @Path("/{id}")
    public PersonResponse update(UUID id, PersonRequest request) {
        Author author = requiredAuthor(id);
        apply(request, author);
        return PersonResponse.from(author);
    }

    @DELETE
    @Path("/{id}")
    public Response delete(UUID id) {
        Author author = requiredAuthor(id);
        if (store.state().documents.values().stream().anyMatch(document -> document.author == author)) {
            throw new jakarta.ws.rs.InternalServerErrorException("Author is referenced by a document");
        }
        store.state().authors.remove(id);
        return Response.noContent().build();
    }

    private Author requiredAuthor(UUID id) {
        Author author = store.state().authors.get(id);
        if (author == null) {
            throw new NotFoundException("Author not found: " + id);
        }
        return author;
    }

    private static void apply(PersonRequest request, Author author) {
        validate(request);
        author.name = request.name();
        author.position = request.position();
        author.email = request.email();
    }

    private static void validate(PersonRequest request) {
        if (request == null || isBlank(request.name()) || isBlank(request.position()) || isBlank(request.email())) {
            throw new BadRequestException("name, position and email are required");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}