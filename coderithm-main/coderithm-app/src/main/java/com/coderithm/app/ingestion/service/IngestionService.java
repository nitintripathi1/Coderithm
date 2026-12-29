package com.coderithm.app.ingestion.service;

import com.coderithm.app.common.exception.ConflictException;
import com.coderithm.app.common.exception.ResourceNotFoundException;
import com.coderithm.app.common.exception.ServiceUnavailableException;
import com.coderithm.app.ingestion.api.dto.IngestionJobResponse;
import com.coderithm.app.ingestion.api.dto.SkippedFileSummary;
import com.coderithm.app.ingestion.config.IngestionExecutorConfig;
import com.coderithm.app.ingestion.domain.IngestionJob;
import com.coderithm.app.ingestion.repository.IngestionJobRepository;
import com.coderithm.app.ingestion.repository.SkippedFileRecordRepository;
import com.coderithm.app.repo.domain.RepositoryEntity;
import com.coderithm.app.repo.service.RepoService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class IngestionService {

    private final RepoService repoService;
    private final GitUrlValidator gitUrlValidator;
    private final IngestionJobRepository jobRepository;
    private final SkippedFileRecordRepository skippedFileRepository;
    private final IngestionPersistenceService persistenceService;
    private final IngestionPipelineService pipelineService;
    private final TaskExecutor ingestionTaskExecutor;

    public IngestionService(RepoService repoService,
                            GitUrlValidator gitUrlValidator,
                            IngestionJobRepository jobRepository,
                            SkippedFileRecordRepository skippedFileRepository,
                            IngestionPersistenceService persistenceService,
                            IngestionPipelineService pipelineService,
                            @Qualifier(IngestionExecutorConfig.INGESTION_EXECUTOR_BEAN) TaskExecutor ingestionTaskExecutor) {
        this.repoService = repoService;
        this.gitUrlValidator = gitUrlValidator;
        this.jobRepository = jobRepository;
        this.skippedFileRepository = skippedFileRepository;
        this.persistenceService = persistenceService;
        this.pipelineService = pipelineService;
        this.ingestionTaskExecutor = ingestionTaskExecutor;
    }

    public IngestionJobResponse startIngestion(UUID repoId, UUID currentUserId, boolean reindex) {
        RepositoryEntity repo = repoService.getOwnedRepoEntity(repoId, currentUserId);
        String validatedUrl = gitUrlValidator.validatePublicGithubUrl(repo.getGithubUrl());
        String validatedBranch = gitUrlValidator.validateBranchName(repo.getDefaultBranch());

        IngestionJob queuedJob;
        try {
            queuedJob = persistenceService.createQueuedJob(repo.getId(), reindex);
        } catch (DataIntegrityViolationException ex) {
            throw new ConflictException("An ingestion job is already queued or running for this repository");
        }

        UUID jobId = queuedJob.getId();
        try {
            ingestionTaskExecutor.execute(() ->
                    pipelineService.executeJob(jobId, repo.getId(), validatedUrl, validatedBranch, reindex));
        } catch (TaskRejectedException ex) {
            persistenceService.deleteRejectedQueuedJob(jobId);
            throw new ServiceUnavailableException("Ingestion capacity is currently full; please try again later");
        }

        return IngestionJobResponse.from(queuedJob, List.of());
    }

    @Transactional(readOnly = true)
    public IngestionJobResponse getLatestStatus(UUID repoId, UUID currentUserId) {
        repoService.getOwnedRepoEntity(repoId, currentUserId);

        IngestionJob latestJob = jobRepository.findTopByRepoIdOrderByCreatedAtDesc(repoId)
                .orElseThrow(() -> new ResourceNotFoundException("No ingestion job found for this repository"));

        List<SkippedFileSummary> skipped = skippedFileRepository
                .findAllByJobIdOrderByFilePathAsc(latestJob.getId())
                .stream()
                .map(SkippedFileSummary::from)
                .toList();

        return IngestionJobResponse.from(latestJob, skipped);
    }
}
