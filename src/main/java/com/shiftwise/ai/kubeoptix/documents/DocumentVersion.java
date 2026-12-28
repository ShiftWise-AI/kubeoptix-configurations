package com.shiftwise.ai.kubeoptix.documents;

import java.time.LocalDateTime;
import java.util.UUID;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import org.hibernate.annotations.Check;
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
@Table(name = "document_versions", uniqueConstraints = @UniqueConstraint(
        name = "uk_document_versions_sequence", columnNames = { "document_id", "sequence" }))
@Check(constraints = "sequence > 0")
public class DocumentVersion extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    public UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "document_id", nullable = false)
    public DocumentRecord document;

    @Column(nullable = false)
    public long sequence;

    @Column(name = "version_label", nullable = false)
    public String versionLabel;

    @Column(columnDefinition = "text", nullable = false)
    public String description;

    @Column(name = "parent_version_id")
    public UUID parentVersionId;

    @Column(name = "restored_from_version_id")
    public UUID restoredFromVersionId;

    @Column(name = "metadata_snapshot", columnDefinition = "text", nullable = false)
    public String metadataSnapshot;

    @Column(name = "manifest_sha256", length = 64, nullable = false)
    public String manifestSha256;

    @Column(name = "size_bytes", nullable = false)
    public long sizeBytes;

    @Column(name = "completeness_status", nullable = false)
    public String completenessStatus;

    @Column(nullable = false)
    public String provenance;

    @Column(name = "created_at", nullable = false)
    public LocalDateTime createdAt;

    @Column(name = "created_by", nullable = false)
    public String createdBy;

    @PrePersist
    void setCreatedAt() {
        createdAt = LocalDateTime.now();
    }
}
