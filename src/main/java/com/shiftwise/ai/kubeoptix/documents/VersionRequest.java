package com.shiftwise.ai.kubeoptix.documents;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public record VersionRequest(String versionNumber, String description, String markdownContent, String documentName) {
}