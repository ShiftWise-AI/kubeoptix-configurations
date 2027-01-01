package com.shiftwise.ai.kubeoptix.documents;

import java.time.LocalDateTime;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIdentityInfo;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
@JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator.class, property = "id")
public class DocumentVersion {
    public UUID id;
    public DocumentRecord document;
    public long sequence;
    public String versionLabel;
    public String description;
    public UUID parentVersionId;
    public UUID restoredFromVersionId;
    public String metadataSnapshot;
    public String manifestSha256;
    public long sizeBytes;
    public String completenessStatus;
    public String provenance;
    public LocalDateTime createdAt;
    public String createdBy;
}
