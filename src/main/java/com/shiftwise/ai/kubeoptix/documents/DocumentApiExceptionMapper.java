package com.shiftwise.ai.kubeoptix.documents;

import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.ErrorResponse;

import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import jakarta.ws.rs.ext.Provider;

@Provider
public class DocumentApiExceptionMapper implements ExceptionMapper<DocumentApiException> {

    @Override
    public Response toResponse(DocumentApiException exception) {
        return Response.status(exception.status())
                .type(MediaType.APPLICATION_JSON)
                .entity(new ErrorResponse(exception.code(), exception.getMessage()))
                .build();
    }
}
