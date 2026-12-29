package com.shiftwise.ai.kubeoptix.documents;

import org.eclipse.microprofile.openapi.annotations.Operation;

import com.shiftwise.ai.kubeoptix.documents.LegacyDocumentMigrationService.MigrationResult;

import jakarta.inject.Inject;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;

@Path("/documents/legacy-migration")
@Produces(MediaType.APPLICATION_JSON)
@StorageTransaction
public class LegacyDocumentMigrationResource {

    @Inject
    LegacyDocumentMigrationService migrationService;

    @POST
    @Operation(
            summary = "Migrate legacy document combinations",
            description = "Consolidates compatible legacy combinations without deleting legacy rows or inventing current versions for conflicts.")
    public MigrationResult migrate(@HeaderParam("X-Kubeoptix-Actor") String actor) {
        return migrationService.migrateAll(actor);
    }
}
