package com.shiftwise.ai.kubeoptix.documents;

import java.time.LocalDateTime;

import com.fasterxml.jackson.annotation.JsonIdentityInfo;
import com.fasterxml.jackson.annotation.ObjectIdGenerators;

import io.quarkus.runtime.annotations.RegisterForReflection;

@RegisterForReflection
@JsonIdentityInfo(generator = ObjectIdGenerators.PropertyGenerator.class, property = "documentName")
public class Document {
    public String documentName;
    public String title;
    public String projectManager;
    public Author author;
    public String costumer;
    public Customer customer;
    public LocalDateTime createdAt;
    public LocalDateTime deletedAt;
}
