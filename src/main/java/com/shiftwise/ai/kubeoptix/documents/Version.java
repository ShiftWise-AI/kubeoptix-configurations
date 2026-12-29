package com.shiftwise.ai.kubeoptix.documents;

import java.time.LocalDateTime;
import java.util.UUID;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
public class Version {
    public UUID id;
    public String versionNumber;
    public String description;
    public String markdownContent;
    public Document document;
    public LocalDateTime createdAt;
}
