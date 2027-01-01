package com.shiftwise.ai.kubeoptix.documents;

import java.time.LocalDateTime;
import java.util.UUID;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public class DocumentVersionOperation {
    public UUID id;
    public DocumentRecord document;
    public String idempotencyKey;
    public String operationType;
    public String requestSha256;
    public UUID versionId;
    public LocalDateTime createdAt;
}
