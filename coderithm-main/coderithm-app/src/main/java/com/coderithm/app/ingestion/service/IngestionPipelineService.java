package com.coderithm.app.ingestion.service;

import com.coderithm.app.common.exception.BadRequestException;
import com.coderithm.app.embedding.service.EmbeddingException;
import com.coderithm.app.embedding.service.EmbeddingService;
import com.coderithm.app.embedding.service.IncompatibleEmbeddingModelException;
import com.coderithm.app.embedding.service.VectorStorageService;
import com.coderithm.app.observability.CoderithmMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class IngestionPipelineService {

    private static final Logger log = LoggerFactory.getLogger(IngestionPipelineService.class);

    private final GitRepositoryCloner cloner;
    private final FileDiscoveryService fileDiscoveryService;
    private final SecretDetectionService secretDetectionService;
    private final ChunkingService chunkingService;
    private final IngestionPersistenceService persistenceService;
    private final EmbeddingService embeddingService;
    private final VectorStorageService vectorStorageService;
    private final CoderithmMetrics metrics;

    public IngestionPipelineService(GitRepositoryCloner cloner,
                                    FileDiscoveryService fileDiscoveryService,
                                    SecretDetectionService secretDetectionService,
                                    ChunkingService chunkingService,
                                    IngestionPersistenceService persistenceService,
                                    EmbeddingService embeddingService,
                                    VectorStorageService vectorStorageService) {
        this(cloner, fileDiscoveryService, secretDetectionService, chunkingService,
                persistenceService, embeddingService, vectorStorageService, new CoderithmMetrics());
    }

    @Autowired
    public IngestionPipelineService(GitRepositoryCloner cloner,
                                    FileDiscoveryService fileDiscoveryService,
                                    SecretDetectionService secretDetectionService,
                                    ChunkingService chunkingService,
                                    IngestionPersistenceService persistenceService,
                                    EmbeddingService embeddingService,
                                    VectorStorageService vectorStorageService,
                                    CoderithmMetrics metrics) {
        this.cloner = cloner;
        this.fileDiscoveryService = fileDiscoveryService;
        this.secretDetectionService = secretDetectionService;
        this.chunkingService = chunkingService;
        this.persistenceService = persistenceService;
        this.embeddingService = embeddingService;
        this.vectorStorageService = vectorStorageService;
        this.metrics = metrics;
    }

    public void executeJob(UUID jobId, UUID repoId, String githubUrl, String defaultBranch, boolean reindex) {
        try {
            persistenceService.markJobRunning(jobId, repoId);

            String configuredModel = embeddingService.configuredModel();
            vectorStorageService.assertModelCompatibleForRepo(repoId, configuredModel, reindex);

            try (ClonedRepository cloned = cloner.clonePublicRepository(githubUrl, defaultBranch)) {
                FileDiscoveryService.DiscoveryResult discovery =
                        fileDiscoveryService.discover(cloned.getWorkspaceDir());

                List<FileDiscoveryService.SkippedFile> allSkipped =
                        new ArrayList<>(discovery.skippedFiles());
                List<IngestionPersistenceService.PreparedFile> preparedFiles = new ArrayList<>();

                for (FileDiscoveryService.DiscoveredFile file : discovery.acceptedFiles()) {
                    SecretDetectionService.SecretScanResult scanResult =
                            secretDetectionService.scan(file.content());

                    if (scanResult.detected()) {
                        log.info("Skipped file '{}' during ingestion job {} due to secret detection category={}",
                                file.relativePath(), jobId, scanResult.category());
                        allSkipped.add(new FileDiscoveryService.SkippedFile(
                                file.relativePath(), "SECRET_DETECTED", scanResult.category()));
                        continue;
                    }

                    List<ChunkingService.ChunkDraft> chunks = chunkingService.chunkFile(
                            file.relativePath(), file.language(), file.content(), cloned.getCommitSha());

                    preparedFiles.add(new IngestionPersistenceService.PreparedFile(
                            file.relativePath(), file.language(), file.contentHash(), chunks));
                }

                Map<String, float[]> embeddingsByHash = resolveEmbeddings(
                        repoId, reindex, preparedFiles, configuredModel);

                persistenceService.applyIngestionResults(
                        jobId,
                        repoId,
                        reindex,
                        cloned.getCommitSha(),
                        discovery.totalFilesDiscovered(),
                        preparedFiles,
                        allSkipped,
                        configuredModel,
                        embeddingsByHash);
                metrics.recordIngestionCompleted();
            }
        } catch (IngestionException | BadRequestException | EmbeddingException | IncompatibleEmbeddingModelException ex) {
            log.warn("Ingestion job {} failed for repository {}: {}", jobId, repoId, ex.getMessage());
            metrics.recordIngestionFailure(ex.getClass().getSimpleName());
            persistenceService.markJobFailed(jobId, repoId, ex.getMessage());
        } catch (Exception ex) {
            log.error("Unexpected error in ingestion job {} for repository {}", jobId, repoId, ex);
            metrics.recordIngestionFailure("unexpected_error");
            persistenceService.markJobFailed(jobId, repoId, "Repository ingestion failed unexpectedly");
        }
    }

    private Map<String, float[]> resolveEmbeddings(UUID repoId,
                                                   boolean reindex,
                                                   List<IngestionPersistenceService.PreparedFile> preparedFiles,
                                                   String configuredModel) {
        Map<String, String> uniqueTexts =
                persistenceService.collectUniqueChunkTextsRequiringEmbedding(repoId, reindex, preparedFiles);
        if (uniqueTexts.isEmpty()) {
            return Map.of();
        }

        Map<String, float[]> reusable = vectorStorageService.findReusableEmbeddings(
                uniqueTexts.keySet(), configuredModel);

        Map<String, String> missingTexts = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : uniqueTexts.entrySet()) {
            if (!reusable.containsKey(entry.getKey())) {
                missingTexts.put(entry.getKey(), entry.getValue());
            }
        }

        Map<String, float[]> resolved = new HashMap<>(reusable);
        if (!missingTexts.isEmpty()) {
            resolved.putAll(embeddingService.embedUniqueTexts(missingTexts));
        }
        return resolved;
    }
}
