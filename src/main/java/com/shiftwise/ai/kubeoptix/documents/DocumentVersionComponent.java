package com.shiftwise.ai.kubeoptix.documents;

import java.util.UUID;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public class DocumentVersionComponent {
    public UUID id;
    public DocumentVersion version;
    public String componentType;
    public String logicalPath;
    public int ordinal;
    public String mediaType;
    public String contentText;
    public byte[] contentBytes;
    public String sha256;
    public long sizeBytes;
    public String metadata;
}
