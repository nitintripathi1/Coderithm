package com.coderithm.app.ingestion.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "ingestion_jobs")
public class IngestionJob {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "repo_id", nullable = false)
    private UUID repoId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private IngestionJobStatus status;

    @Column(nullable = false)
    private boolean reindex;

    @Column(name = "commit_sha", length = 64)
    private String commitSha;

    @Column(name = "total_files_discovered", nullable = false)
    private int totalFilesDiscovered;

    @Column(name = "files_processed", nullable = false)
    private int filesProcessed;

    @Column(name = "files_skipped", nullable = false)
    private int filesSkipped;

    @Column(name = "chunks_created", nullable = false)
    private int chunksCreated;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected IngestionJob() {
    }

    public IngestionJob(UUID repoId, boolean reindex) {
        this.repoId = repoId;
        this.reindex = reindex;
        this.status = IngestionJobStatus.QUEUED;
    }

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public void markRunning(Instant startedAt) {
        this.status = IngestionJobStatus.RUNNING;
        this.startedAt = startedAt;
    }

    public void markCompleted(String commitSha,
                              int totalFilesDiscovered,
                              int filesProcessed,
                              int filesSkipped,
                              int chunksCreated,
                              Instant completedAt) {
        this.status = IngestionJobStatus.COMPLETED;
        this.commitSha = commitSha;
        this.totalFilesDiscovered = totalFilesDiscovered;
        this.filesProcessed = filesProcessed;
        this.filesSkipped = filesSkipped;
        this.chunksCreated = chunksCreated;
        this.completedAt = completedAt;
        this.errorMessage = null;
    }

    public void markFailed(String errorMessage, Instant completedAt) {
        this.status = IngestionJobStatus.FAILED;
        this.errorMessage = truncateError(errorMessage);
        this.completedAt = completedAt;
    }

    private String truncateError(String msg) {
        if (msg == null) {
            return "Ingestion failed";
        }
        return msg.length() <= 1000 ? msg : msg.substring(0, 1000);
    }

    public UUID getId() {
        return id;
    }

    public UUID getRepoId() {
        return repoId;
    }

    public IngestionJobStatus getStatus() {
        return status;
    }

    public boolean isReindex() {
        return reindex;
    }

    public String getCommitSha() {
        return commitSha;
    }

    public int getTotalFilesDiscovered() {
        return totalFilesDiscovered;
    }

    public int getFilesProcessed() {
        return filesProcessed;
    }

    public int getFilesSkipped() {
        return filesSkipped;
    }

    public int getChunksCreated() {
        return chunksCreated;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
