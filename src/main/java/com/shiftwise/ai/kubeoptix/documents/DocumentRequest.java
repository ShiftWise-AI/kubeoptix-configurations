package com.shiftwise.ai.kubeoptix.documents;

import java.util.UUID;

import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DraftRequest;
import com.shiftwise.ai.kubeoptix.documents.DocumentVersionContracts.DocumentMetadata;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public record DocumentRequest(
        String documentName,
        String title,
        String projectManager,
        String costumer,
        UUID authorId,
        UUID costumersListId,
        String name,
        String description,
        String locale,
        DocumentMetadata metadata,
        String alias,
        DraftRequest draft) {

    public DocumentRequest(
            String documentName,
            String title,
            String projectManager,
            String costumer,
            UUID authorId,
            UUID costumersListId) {
        this(documentName, title, projectManager, costumer, authorId, costumersListId,
                null, null, null, null, null, null);
    }
}