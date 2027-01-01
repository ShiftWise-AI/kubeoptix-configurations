package com.shiftwise.ai.kubeoptix.documents;

import java.time.LocalDateTime;
import java.util.UUID;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public record VersionResponse(UUID id, String versionNumber, String description, String markdownContent,
    String documentName, LocalDateTime createdAt) {

    static VersionResponse from(Version version) {
        return new VersionResponse(version.id, version.versionNumber, version.description, version.markdownContent,
            version.document.documentName, version.createdAt);
    }
}