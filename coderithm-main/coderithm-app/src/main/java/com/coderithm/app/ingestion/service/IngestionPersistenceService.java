package com.coderithm.app.ingestion.service;

import com.coderithm.app.common.event.RepositoryCacheInvalidationEvent;
import com.coderithm.app.common.exception.ConflictException;
import com.coderithm.app.common.exception.ResourceNotFoundException;
import com.coderithm.app.embedding.service.EmbeddingException;
import com.coderithm.app.embedding.service.VectorStorageService;
import com.coderithm.app.ingestion.domain.CodeChunk;
import com.coderithm.app.ingestion.domain.IndexedFile;
import com.coderithm.app.ingestion.domain.IngestionJob;
import com.coderithm.app.ingestion.domain.IngestionJobStatus;
import com.coderithm.app.ingestion.domain.SkippedFileRecord;
import com.coderithm.app.ingestion.repository.CodeChunkRepository;
import com.coderithm.app.ingestion.repository.IndexedFileRepository;
import com.coderithm.app.ingestion.repository.IngestionJobRepository;
import com.coderithm.app.ingestion.repository.SkippedFileRecordRepository;
import com.coderithm.app.repo.domain.RepoStatus;
import com.coderithm.app.repo.service.RepoService;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class IngestionPersistenceService {

    private static final List<IngestionJobStatus> ACTIVE_STATUSES = List.of(IngestionJobStatus.QUEUED,
            IngestionJobStatus.RUNNING);

    private final IngestionJobRepository jobRepository;
    private final IndexedFileRepository indexedFileRepository;
    private final CodeChunkRepository codeChunkRepository;
    private final SkippedFileRecordRepository skippedFileRepository;
    private final VectorStorageService vectorStorageService;
    private final RepoService repoService;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public IngestionPersistenceService(IngestionJobRepository jobRepository,
            IndexedFileRepository indexedFileRepository,
            CodeChunkRepository codeChunkRepository,
            SkippedFileRecordRepository skippedFileRepository,
            VectorStorageService vectorStorageService,
            RepoService repoService,
            ApplicationEventPublisher eventPublisher,
            Clock clock) {
        this.jobRepository = jobRepository;
        this.indexedFileRepository = indexedFileRepository;
        this.codeChunkRepository = codeChunkRepository;
        this.skippedFileRepository = skippedFileRepository;
        this.vectorStorageService = vectorStorageService;
        this.repoService = repoService;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    @Transactional
    public IngestionJob createQueuedJob(UUID repoId, boolean reindex) {
        if (jobRepository.existsByRepoIdAndStatusIn(repoId, ACTIVE_STATUSES)) {
            throw new ConflictException("An ingestion job is already queued or running for this repository");
        }
        IngestionJob job = new IngestionJob(repoId, reindex);
        return jobRepository.saveAndFlush(job);
    }

    @Transactional
    public void deleteRejectedQueuedJob(UUID jobId) {
        jobRepository.deleteById(jobId);
    }

    @Transactional
    public void markJobRunning(UUID jobId, UUID repoId) {
        IngestionJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Ingestion job not found"));
        job.markRunning(clock.instant());
        jobRepository.save(job);
        repoService.updateStatus(repoId, RepoStatus.INDEXING);
    }

    @Transactional(readOnly = true)
    public Map<String, String> collectUniqueChunkTextsRequiringEmbedding(UUID repoId,
            boolean reindex,
            List<PreparedFile> preparedFiles) {
        Map<String, String> existingHashes = Map.of();
        if (!reindex) {
            existingHashes = loadExistingFileHashes(repoId);
        }

        Map<String, String> hashToText = new LinkedHashMap<>();
        for (PreparedFile file : preparedFiles) {
            if (!reindex && file.contentHash().equals(existingHashes.get(file.filePath()))) {
                continue;
            }
            for (ChunkingService.ChunkDraft draft : file.chunks()) {
                hashToText.putIfAbsent(draft.contentHash(), draft.content());
            }
        }
        return hashToText;
    }

    @Transactional
    public void applyIngestionResults(UUID jobId,
            UUID repoId,
            boolean reindex,
            String commitSha,
            int totalDiscovered,
            List<PreparedFile> preparedFiles,
            List<FileDiscoveryService.SkippedFile> skippedFiles,
            String embeddingModel,
            Map<String, float[]> embeddingsByContentHash) {
        IngestionJob job = jobRepository.findById(jobId)
                .orElseThrow(() -> new ResourceNotFoundException("Ingestion job not found"));

        List<CodeChunk> savedChunks;
        if (reindex) {
            savedChunks = persistFullReindex(repoId, commitSha, preparedFiles);
        } else {
            savedChunks = persistIncremental(repoId, commitSha, preparedFiles);
        }

        if (!savedChunks.isEmpty()) {
            codeChunkRepository.flush();
            List<VectorStorageService.ChunkEmbeddingRecord> vectorRecords = new ArrayList<>(savedChunks.size());
            for (CodeChunk chunk : savedChunks) {
                float[] vector = embeddingsByContentHash.get(chunk.getContentHash());
                if (vector == null) {
                    throw new EmbeddingException(
                            "Missing embedding vector for chunk content hash " + chunk.getContentHash());
                }
                vectorRecords.add(new VectorStorageService.ChunkEmbeddingRecord(
                        chunk.getId(),
                        chunk.getRepoId(),
                        chunk.getFilePath(),
                        chunk.getLanguage(),
                        chunk.getStartLine(),
                        chunk.getEndLine(),
                        chunk.getCommitSha(),
                        chunk.getContentHash(),
                        vector));
            }
            vectorStorageService.storeChunkEmbeddings(vectorRecords, embeddingModel);
        }

        if (!skippedFiles.isEmpty()) {
            List<SkippedFileRecord> records = skippedFiles.stream()
                    .map(s -> new SkippedFileRecord(jobId, s.relativePath(), s.reason(), s.category()))
                    .toList();
            skippedFileRepository.saveAll(records);
        }

        job.markCompleted(
                commitSha,
                totalDiscovered,
                preparedFiles.size(),
                skippedFiles.size(),
                savedChunks.size(),
                clock.instant());
        jobRepository.save(job);
        repoService.updateStatus(repoId, RepoStatus.READY);
        eventPublisher.publishEvent(new RepositoryCacheInvalidationEvent(
                repoId,
                RepositoryCacheInvalidationEvent.Reason.INGESTED_OR_REINDEXED));
    }

    @Transactional
    public void markJobFailed(UUID jobId, UUID repoId, String safeErrorMessage) {
        jobRepository.findById(jobId).ifPresent(job -> {
            job.markFailed(safeErrorMessage, clock.instant());
            jobRepository.save(job);
        });
        repoService.updateStatus(repoId, RepoStatus.FAILED);
    }

    private Map<String, String> loadExistingFileHashes(UUID repoId) {
        List<IndexedFile> existingFiles = indexedFileRepository.findAllByRepoId(repoId);
        Map<String, String> map = new HashMap<>(existingFiles.size());
        for (IndexedFile existing : existingFiles) {
            map.put(existing.getFilePath(), existing.getContentHash());
        }
        return map;
    }

    private List<CodeChunk> persistFullReindex(UUID repoId, String commitSha, List<PreparedFile> preparedFiles) {
        vectorStorageService.deleteByRepoId(repoId);
        codeChunkRepository.deleteAllByRepoId(repoId);
        indexedFileRepository.deleteAllByRepoId(repoId);
        codeChunkRepository.flush();
        indexedFileRepository.flush();

        List<IndexedFile> newFiles = new ArrayList<>();
        List<CodeChunk> newChunks = new ArrayList<>();

        for (PreparedFile file : preparedFiles) {
            newFiles.add(new IndexedFile(
                    repoId, file.filePath(), file.language(), file.contentHash(), commitSha, file.chunks().size()));
            for (ChunkingService.ChunkDraft draft : file.chunks()) {
                newChunks.add(toEntity(repoId, draft));
            }
        }

        if (!newFiles.isEmpty()) {
            indexedFileRepository.saveAll(newFiles);
        }
        return newChunks.isEmpty() ? List.of() : codeChunkRepository.saveAll(newChunks);
    }

    private List<CodeChunk> persistIncremental(UUID repoId, String commitSha, List<PreparedFile> preparedFiles) {
        List<IndexedFile> existingFiles = indexedFileRepository.findAllByRepoId(repoId);
        Map<String, IndexedFile> existingByPath = new HashMap<>();
        for (IndexedFile existing : existingFiles) {
            existingByPath.put(existing.getFilePath(), existing);
        }

        Set<String> currentPaths = new HashSet<>();
        for (PreparedFile file : preparedFiles) {
            currentPaths.add(file.filePath());
        }

        for (IndexedFile existing : existingFiles) {
            if (!currentPaths.contains(existing.getFilePath())) {
                codeChunkRepository.deleteAllByRepoIdAndFilePath(repoId, existing.getFilePath());
                indexedFileRepository.delete(existing);
            }
        }
        codeChunkRepository.flush();
        indexedFileRepository.flush();

        List<IndexedFile> filesToSave = new ArrayList<>();
        List<CodeChunk> chunksToSave = new ArrayList<>();

        for (PreparedFile file : preparedFiles) {
            IndexedFile existing = existingByPath.get(file.filePath());
            if (existing != null && existing.getContentHash().equals(file.contentHash())) {
                // File content hash unchanged: keep existing chunks and embeddings untouched
                continue;
            }

            if (existing != null) {
                codeChunkRepository.deleteAllByRepoIdAndFilePath(repoId, file.filePath());
                codeChunkRepository.flush();
                existing.updateMetadata(file.language(), file.contentHash(), commitSha, file.chunks().size());
                filesToSave.add(existing);
            } else {
                filesToSave.add(new IndexedFile(
                        repoId, file.filePath(), file.language(), file.contentHash(), commitSha, file.chunks().size()));
            }

            for (ChunkingService.ChunkDraft draft : file.chunks()) {
                chunksToSave.add(toEntity(repoId, draft));
            }
        }

        if (!filesToSave.isEmpty()) {
            indexedFileRepository.saveAll(filesToSave);
        }
        return chunksToSave.isEmpty() ? List.of() : codeChunkRepository.saveAll(chunksToSave);
    }

    private CodeChunk toEntity(UUID repoId, ChunkingService.ChunkDraft draft) {
        return new CodeChunk(
                repoId,
                draft.filePath(),
                draft.language(),
                draft.startLine(),
                draft.endLine(),
                draft.commitSha(),
                draft.contentHash(),
                draft.content());
    }

    public record PreparedFile(
            String filePath,
            String language,
            String contentHash,
            List<ChunkingService.ChunkDraft> chunks) {
    }
}
