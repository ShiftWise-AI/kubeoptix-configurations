package com.shiftwise.ai.kubeoptix.documents;

import java.time.LocalDateTime;
import java.util.UUID;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public class DocumentDraft {
    public UUID id;
    public DocumentRecord document;
    public String payload;
    public UUID expectedCurrentVersionId;
    public String updatedBy;
    public LocalDateTime updatedAt;
}
