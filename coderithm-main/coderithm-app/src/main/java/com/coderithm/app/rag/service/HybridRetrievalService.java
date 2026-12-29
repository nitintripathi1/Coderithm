package com.coderithm.app.rag.service;

import com.coderithm.app.embedding.domain.VectorChunkMatch;
import com.coderithm.app.embedding.service.VectorStorageService;
import com.coderithm.app.observability.CoderithmMetrics;
import com.coderithm.app.rag.config.RagProperties;
import com.coderithm.app.rag.domain.KeywordChunkMatch;
import com.coderithm.app.rag.domain.RetrievedChunk;
import com.coderithm.app.repo.service.RepoService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class HybridRetrievalService {

    private final RepoService repoService;
    private final VectorStorageService vectorStorageService;
    private final KeywordSearchService keywordSearchService;
    private final RagProperties ragProperties;
    private final RetrievalReranker reranker;
    private final CoderithmMetrics metrics;

    public HybridRetrievalService(RepoService repoService,
            VectorStorageService vectorStorageService,
            KeywordSearchService keywordSearchService,
            RagProperties ragProperties) {
        this(repoService, vectorStorageService, keywordSearchService, ragProperties,
                new RetrievalReranker(), new CoderithmMetrics());
    }

    @Autowired
    public HybridRetrievalService(RepoService repoService,
            VectorStorageService vectorStorageService,
            KeywordSearchService keywordSearchService,
            RagProperties ragProperties,
            RetrievalReranker reranker,
            CoderithmMetrics metrics) {
        this.repoService = repoService;
        this.vectorStorageService = vectorStorageService;
        this.keywordSearchService = keywordSearchService;
        this.ragProperties = ragProperties;
        this.reranker = reranker;
        this.metrics = metrics;
    }

    @Transactional(readOnly = true)
    public List<RetrievedChunk> retrieve(UUID repoId,
            UUID currentUserId,
            String queryText,
            String language,
            String filePathPrefix) {
        return retrieve(repoId, currentUserId, queryText, language, filePathPrefix, ragProperties.finalTopK());
    }

    @Transactional(readOnly = true)
    public List<RetrievedChunk> retrieve(UUID repoId,
            UUID currentUserId,
            String queryText,
            String language,
            String filePathPrefix,
            Integer topKOverride) {
        return retrieveWithStrategy(
                repoId, currentUserId, queryText, language, filePathPrefix, topKOverride, RetrievalStrategy.HYBRID_RRF);
    }

    @Transactional(readOnly = true)
    public List<RetrievedChunk> retrieveWithStrategy(UUID repoId,
            UUID currentUserId,
            String queryText,
            String language,
            String filePathPrefix,
            Integer topKOverride,
            RetrievalStrategy strategy) {
        repoService.getOwnedRepoEntity(repoId, currentUserId);
        if (queryText == null || queryText.isBlank()) {
            return List.of();
        }

        long startNanos = System.nanoTime();
        RetrievalStrategy effectiveStrategy = strategy == null ? RetrievalStrategy.HYBRID_RRF : strategy;
        try {
            String normalizedLanguage = normalizeOptionalFilter(language);
            String normalizedPathPrefix = normalizeOptionalFilter(filePathPrefix);
            int effectiveFinalTopK = topKOverride != null && topKOverride > 0
                    ? topKOverride
                    : ragProperties.finalTopK();

            Map<String, Object> metadataFilter = normalizedLanguage != null
                    ? Map.of("language", normalizedLanguage)
                    : Map.of();

            List<VectorChunkMatch> vectorMatches = vectorStorageService.similaritySearch(
                    repoId,
                    queryText,
                    ragProperties.vectorTopK(),
                    metadataFilter,
                    normalizedPathPrefix);

            if (effectiveStrategy == RetrievalStrategy.VECTOR_ONLY) {
                return mergeWithRrf(vectorMatches, List.of(), ragProperties.rrfK(), effectiveFinalTopK);
            }

            List<KeywordChunkMatch> keywordMatches = keywordSearchService.search(
                    repoId,
                    queryText,
                    ragProperties.keywordTopK(),
                    normalizedLanguage,
                    normalizedPathPrefix);

            if (effectiveStrategy == RetrievalStrategy.HYBRID_RERANK) {
                int candidatePoolSize = Math.max(effectiveFinalTopK * 3, 15);
                List<RetrievedChunk> candidates = mergeWithRrf(
                        vectorMatches, keywordMatches, ragProperties.rrfK(), candidatePoolSize);
                return reranker.rerank(queryText, candidates, effectiveFinalTopK);
            }

            return mergeWithRrf(vectorMatches, keywordMatches, ragProperties.rrfK(), effectiveFinalTopK);
        } finally {
            metrics.recordRetrievalLatency(System.nanoTime() - startNanos, effectiveStrategy.name());
        }
    }

    public enum RetrievalStrategy {
        VECTOR_ONLY,
        HYBRID_RRF,
        HYBRID_RERANK
    }

    public List<RetrievedChunk> mergeWithRrf(List<VectorChunkMatch> vectorMatches,
            List<KeywordChunkMatch> keywordMatches,
            int rrfK,
            int finalTopK) {
        if (rrfK <= 0) {
            throw new IllegalArgumentException("rrfK must be positive");
        }
        if (finalTopK <= 0) {
            throw new IllegalArgumentException("finalTopK must be positive");
        }

        Map<UUID, MutableCandidate> merged = new LinkedHashMap<>();

        if (vectorMatches != null) {
            for (int i = 0; i < vectorMatches.size(); i++) {
                VectorChunkMatch match = vectorMatches.get(i);
                int rank = i + 1;
                MutableCandidate candidate = merged.computeIfAbsent(match.chunkId(), id -> new MutableCandidate(
                        match.chunkId(),
                        match.repoId(),
                        match.filePath(),
                        match.language(),
                        match.startLine(),
                        match.endLine(),
                        match.commitSha(),
                        match.content()));
                if (candidate.vectorRank == null) {
                    candidate.vectorRank = rank;
                    candidate.vectorSimilarity = match.similarity();
                    candidate.rrfScore += 1.0 / (rrfK + rank);
                }
            }
        }

        if (keywordMatches != null) {
            for (int i = 0; i < keywordMatches.size(); i++) {
                KeywordChunkMatch match = keywordMatches.get(i);
                int rank = i + 1;
                MutableCandidate candidate = merged.computeIfAbsent(match.chunkId(), id -> new MutableCandidate(
                        match.chunkId(),
                        match.repoId(),
                        match.filePath(),
                        match.language(),
                        match.startLine(),
                        match.endLine(),
                        match.commitSha(),
                        match.content()));
                if (candidate.keywordRank == null) {
                    candidate.keywordRank = rank;
                    candidate.keywordScore = match.score();
                    candidate.rrfScore += 1.0 / (rrfK + rank);
                }
            }
        }

        return merged.values().stream()
                .map(MutableCandidate::toRetrievedChunk)
                .sorted(Comparator.comparingDouble(RetrievedChunk::rrfScore).reversed()
                        .thenComparing(chunk -> chunk.keywordScore() != null ? chunk.keywordScore() : -1.0,
                                Comparator.reverseOrder())
                        .thenComparing(chunk -> chunk.vectorSimilarity() != null ? chunk.vectorSimilarity() : -1.0,
                                Comparator.reverseOrder())
                        .thenComparing(RetrievedChunk::filePath)
                        .thenComparingInt(RetrievedChunk::startLine)
                        .thenComparing(RetrievedChunk::chunkId))
                .limit(finalTopK)
                .toList();
    }

    private String normalizeOptionalFilter(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private static final class MutableCandidate {
        private final UUID chunkId;
        private final UUID repoId;
        private final String filePath;
        private final String language;
        private final int startLine;
        private final int endLine;
        private final String commitSha;
        private final String content;
        private Integer vectorRank;
        private Integer keywordRank;
        private Double vectorSimilarity;
        private Double keywordScore;
        private double rrfScore;

        private MutableCandidate(UUID chunkId,
                                 UUID repoId,
                                 String filePath,
                                 String language,
                                 int startLine,
                                 int endLine,
                                 String commitSha,
                                 String content) {
            this.chunkId = chunkId;
            this.repoId = repoId;
            this.filePath = filePath;
            this.language = language;
            this.startLine = startLine;
            this.endLine = endLine;
            this.commitSha = commitSha;
            this.content = content;
        }

        private RetrievedChunk toRetrievedChunk() {
            return new RetrievedChunk(
                    chunkId,
                    repoId,
                    filePath,
                    language,
                    startLine,
                    endLine,
                    commitSha,
                    content,
                    vectorRank,
                    keywordRank,
                    vectorSimilarity,
                    keywordScore,
                    rrfScore
            );
        }
    }
}
