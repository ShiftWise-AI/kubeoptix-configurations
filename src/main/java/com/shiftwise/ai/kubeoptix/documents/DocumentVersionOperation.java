package com.shiftwise.ai.kubeoptix.documents;

import java.time.LocalDateTime;
import java.util.UUID;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(name = "document_version_operations", uniqueConstraints = @UniqueConstraint(
        name = "uk_document_version_operations_key", columnNames = { "document_id", "idempotency_key" }))
public class DocumentVersionOperation extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    public UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "document_id", nullable = false)
    public DocumentRecord document;

    @Column(name = "idempotency_key", nullable = false)
    public String idempotencyKey;

    @Column(name = "operation_type", nullable = false)
    public String operationType;

    @Column(name = "request_sha256", length = 64, nullable = false)
    public String requestSha256;

    @Column(name = "version_id", nullable = false)
    public UUID versionId;

    @Column(name = "created_at", nullable = false)
    public LocalDateTime createdAt;

    @PrePersist
    void setCreatedAt() {
        createdAt = LocalDateTime.now();
    }
}
