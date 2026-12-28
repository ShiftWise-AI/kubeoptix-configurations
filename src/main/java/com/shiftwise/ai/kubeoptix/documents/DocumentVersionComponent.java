package com.shiftwise.ai.kubeoptix.documents;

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
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

@Entity
@Table(name = "document_version_components", uniqueConstraints = @UniqueConstraint(
        name = "uk_document_version_components_path", columnNames = { "version_id", "logical_path" }))
@Check(constraints = "(content_text is not null and content_bytes is null) "
        + "or (content_text is null and content_bytes is not null)")
public class DocumentVersionComponent extends PanacheEntityBase {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    public UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "version_id", nullable = false)
    public DocumentVersion version;

    @Column(name = "component_type", nullable = false)
    public String componentType;

    @Column(name = "logical_path", nullable = false)
    public String logicalPath;

    @Column(nullable = false)
    public int ordinal;

    @Column(name = "media_type", nullable = false)
    public String mediaType;

    @Column(name = "content_text", columnDefinition = "text")
    public String contentText;

    @Column(name = "content_bytes", columnDefinition = "bytea")
    public byte[] contentBytes;

    @Column(length = 64, nullable = false)
    public String sha256;

    @Column(name = "size_bytes", nullable = false)
    public long sizeBytes;

    @Column(columnDefinition = "text", nullable = false)
    public String metadata;
}
