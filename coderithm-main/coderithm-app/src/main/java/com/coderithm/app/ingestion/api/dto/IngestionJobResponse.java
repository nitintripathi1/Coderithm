package com.coderithm.app.ingestion.api.dto;

import com.coderithm.app.ingestion.domain.IngestionJob;
import com.coderithm.app.ingestion.domain.IngestionJobStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record IngestionJobResponse(
        UUID jobId,
        UUID repoId,
        IngestionJobStatus status,
        boolean reindex,
        String commitSha,
        int totalFilesDiscovered,
        int filesProcessed,
        int filesSkipped,
        int chunksCreated,
        String errorMessage,
        Instant startedAt,
        Instant completedAt,
        Instant createdAt,
        List<SkippedFileSummary> skippedFiles
) {
    public static IngestionJobResponse from(IngestionJob job, List<SkippedFileSummary> skippedFiles) {
        return new IngestionJobResponse(
                job.getId(),
                job.getRepoId(),
                job.getStatus(),
                job.isReindex(),
                job.getCommitSha(),
                job.getTotalFilesDiscovered(),
                job.getFilesProcessed(),
                job.getFilesSkipped(),
                job.getChunksCreated(),
                job.getErrorMessage(),
                job.getStartedAt(),
                job.getCompletedAt(),
                job.getCreatedAt(),
                skippedFiles
        );
    }
}
