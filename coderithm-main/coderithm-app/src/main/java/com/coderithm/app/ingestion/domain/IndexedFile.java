package com.coderithm.app.ingestion.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "indexed_files")
public class IndexedFile {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "repo_id", nullable = false)
    private UUID repoId;

    @Column(name = "file_path", nullable = false, length = 1000)
    private String filePath;

    @Column(nullable = false, length = 50)
    private String language;

    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    @Column(name = "commit_sha", nullable = false, length = 64)
    private String commitSha;

    @Column(name = "chunk_count", nullable = false)
    private int chunkCount;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected IndexedFile() {
    }

    public IndexedFile(UUID repoId,
                       String filePath,
                       String language,
                       String contentHash,
                       String commitSha,
                       int chunkCount) {
        this.repoId = repoId;
        this.filePath = filePath;
        this.language = language;
        this.contentHash = contentHash;
        this.commitSha = commitSha;
        this.chunkCount = chunkCount;
    }

    @PrePersist
    @PreUpdate
    void touch() {
        this.updatedAt = Instant.now();
    }

    public void updateMetadata(String language, String contentHash, String commitSha, int chunkCount) {
        this.language = language;
        this.contentHash = contentHash;
        this.commitSha = commitSha;
        this.chunkCount = chunkCount;
    }

    public UUID getId() {
        return id;
    }

    public UUID getRepoId() {
        return repoId;
    }

    public String getFilePath() {
        return filePath;
    }

    public String getLanguage() {
        return language;
    }

    public String getContentHash() {
        return contentHash;
    }

    public String getCommitSha() {
        return commitSha;
    }

    public int getChunkCount() {
        return chunkCount;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
