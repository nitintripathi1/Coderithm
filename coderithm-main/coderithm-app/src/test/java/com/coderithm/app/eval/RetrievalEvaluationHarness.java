package com.coderithm.app.eval;

import com.coderithm.app.common.util.Sha256Util;
import com.coderithm.app.embedding.service.EmbeddingService;
import com.coderithm.app.ingestion.api.dto.IngestionJobResponse;
import com.coderithm.app.ingestion.config.IngestionProperties;
import com.coderithm.app.ingestion.domain.IngestionJob;
import com.coderithm.app.ingestion.service.ChunkingService;
import com.coderithm.app.ingestion.service.IngestionPersistenceService;
import com.coderithm.app.observability.CoderithmMetrics;
import com.coderithm.app.rag.domain.RetrievedChunk;
import com.coderithm.app.rag.service.HybridRetrievalService;
import com.coderithm.app.rag.service.HybridRetrievalService.RetrievalStrategy;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Reproducible offline evaluation harness for Coderithm RAG retrieval.
 * Executes all retrieval experiments directly against Testcontainers PostgreSQL (pgvector + FTS)
 * and renders a Markdown report exclusively from observed measurements.
 */
public class RetrievalEvaluationHarness {

    private static final int TOP_K = 5;
    private static final String COMMIT_SHA = "eval000000000000000000000000000000000001";

    private final ObjectMapper objectMapper;
    private final IngestionPersistenceService persistenceService;
    private final EmbeddingService embeddingService;
    private final HybridRetrievalService retrievalService;
    private final IngestionProperties baseIngestionProperties;

    public RetrievalEvaluationHarness(ObjectMapper objectMapper,
                                      IngestionPersistenceService persistenceService,
                                      EmbeddingService embeddingService,
                                      HybridRetrievalService retrievalService,
                                      IngestionProperties baseIngestionProperties) {
        this.objectMapper = objectMapper;
        this.persistenceService = persistenceService;
        this.embeddingService = embeddingService;
        this.retrievalService = retrievalService;
        this.baseIngestionProperties = baseIngestionProperties;
    }

    public List<GoldenQuestion> loadGoldenDataset() throws IOException {
        try (InputStream is = getClass().getClassLoader().getResourceAsStream("eval/golden-dataset.json")) {
            if (is == null) {
                throw new IllegalStateException("eval/golden-dataset.json not found on test classpath");
            }
            return objectMapper.readValue(is, new TypeReference<>() {
            });
        }
    }

    public IndexStats indexCorpus(UUID repoId, int chunkSizeLines, boolean includeFilePathHeaders) {
        int overlap = Math.max(4, chunkSizeLines / 6);
        int maxChars = Math.max(1600, chunkSizeLines * 60);

        IngestionProperties scopedProps = new IngestionProperties(
                baseIngestionProperties.workspaceDir(),
                baseIngestionProperties.cloneTimeoutSeconds(),
                baseIngestionProperties.maxRepoSizeBytes(),
                baseIngestionProperties.maxFileSizeBytes(),
                baseIngestionProperties.maxFileCount(),
                baseIngestionProperties.executorCorePoolSize(),
                baseIngestionProperties.executorMaxPoolSize(),
                baseIngestionProperties.executorQueueCapacity(),
                baseIngestionProperties.excludedDirectories(),
                new IngestionProperties.ChunkingProperties(chunkSizeLines, overlap, maxChars));

        ChunkingService customChunker = new ChunkingService(scopedProps);
        Map<String, SampleCorpusBuilder.CorpusFile> corpus = SampleCorpusBuilder.buildCorpus();
        List<IngestionPersistenceService.PreparedFile> preparedFiles = new ArrayList<>(corpus.size());
        int totalChunks = 0;

        for (SampleCorpusBuilder.CorpusFile file : corpus.values()) {
            List<ChunkingService.ChunkDraft> chunks = customChunker.chunkFile(
                    file.filePath(),
                    file.language(),
                    file.content(),
                    COMMIT_SHA,
                    includeFilePathHeaders);
            totalChunks += chunks.size();
            String fileContentHash = Sha256Util.sha256Hex(file.content() + "|hdr=" + includeFilePathHeaders + "|max=" + chunkSizeLines);
            preparedFiles.add(new IngestionPersistenceService.PreparedFile(
                    file.filePath(),
                    file.language(),
                    fileContentHash,
                    chunks));
        }

        IngestionJob job = persistenceService.createQueuedJob(repoId, true);
        persistenceService.markJobRunning(job.getId(), repoId);

        String model = embeddingService.configuredModel();
        Map<String, String> textsToEmbed = persistenceService.collectUniqueChunkTextsRequiringEmbedding(
                repoId, true, preparedFiles);
        Map<String, float[]> vectors = embeddingService.embedUniqueTexts(textsToEmbed);

        persistenceService.applyIngestionResults(
                job.getId(),
                repoId,
                true,
                COMMIT_SHA,
                corpus.size(),
                preparedFiles,
                List.of(),
                model,
                vectors);

        return new IndexStats(corpus.size(), totalChunks, textsToEmbed.size());
    }

    public EvaluationRunResult evaluate(String label,
                                        UUID repoId,
                                        UUID ownerId,
                                        List<GoldenQuestion> questions,
                                        RetrievalStrategy strategy,
                                        int chunkSizeLines,
                                        boolean filePathHeaders,
                                        IndexStats indexStats) {
        int hitsAt1 = 0;
        int hitsAtK = 0;
        double reciprocalRankSum = 0.0;
        double keywordCoverageSum = 0.0;
        long totalLatencyNanos = 0L;
        long totalContextTokens = 0L;
        long totalQueryTokens = 0L;
        List<QuestionOutcome> perQuestion = new ArrayList<>(questions.size());

        // Warm-up query to stabilize JIT / PostgreSQL plan cache without counting into latency
        if (!questions.isEmpty()) {
            retrievalService.retrieveWithStrategy(
                    repoId, ownerId, questions.getFirst().question(), null, null, TOP_K, strategy);
        }

        for (GoldenQuestion q : questions) {
            long startNanos = System.nanoTime();
            List<RetrievedChunk> results = retrievalService.retrieveWithStrategy(
                    repoId, ownerId, q.question(), null, null, TOP_K, strategy);
            long elapsedNanos = System.nanoTime() - startNanos;
            totalLatencyNanos += elapsedNanos;

            int firstMatchRank = findFirstRelevantRank(results, q.expectedFilePaths());
            if (firstMatchRank == 1) {
                hitsAt1++;
            }
            if (firstMatchRank > 0) {
                hitsAtK++;
                reciprocalRankSum += 1.0 / firstMatchRank;
            }

            double kwCoverage = computeKeywordCoverage(results, q.expectedKeywords());
            keywordCoverageSum += kwCoverage;

            long contextTokens = 0L;
            for (RetrievedChunk chunk : results) {
                contextTokens += CoderithmMetrics.estimateTokens(chunk.content());
            }
            long queryTokens = CoderithmMetrics.estimateTokens(q.question());
            totalContextTokens += contextTokens;
            totalQueryTokens += queryTokens;

            perQuestion.add(new QuestionOutcome(
                    q.id(),
                    q.category(),
                    firstMatchRank,
                    kwCoverage,
                    elapsedNanos / 1_000_000.0,
                    contextTokens + queryTokens));
        }

        int n = questions.size();
        double hitAt1 = (double) hitsAt1 / n;
        double hitAtK = (double) hitsAtK / n;
        double mrr = reciprocalRankSum / n;
        double avgKeywordCoverage = keywordCoverageSum / n;
        double avgLatencyMs = (totalLatencyNanos / 1_000_000.0) / n;
        double avgTokensPerQuery = (double) (totalContextTokens + totalQueryTokens) / n;
        long totalTokens = totalContextTokens + totalQueryTokens;

        return new EvaluationRunResult(
                label,
                strategy,
                chunkSizeLines,
                filePathHeaders,
                indexStats.totalFiles(),
                indexStats.totalChunks(),
                n,
                hitAt1,
                hitAtK,
                mrr,
                avgKeywordCoverage,
                avgLatencyMs,
                avgTokensPerQuery,
                totalTokens,
                perQuestion);
    }

    public String renderMarkdownReport(List<EvaluationRunResult> strategyResults,
                                       List<EvaluationRunResult> chunkSizeResults,
                                       List<EvaluationRunResult> headerResults,
                                       int goldenCount) {
        StringBuilder md = new StringBuilder();
        md.append("# Coderithm RAG Retrieval Evaluation Report\n\n");
        md.append("- **Generated At**: `").append(Instant.now()).append("`\n");
        md.append("- **Golden Dataset Size**: ").append(goldenCount).append(" codebase questions across `auth`, `repo`, `ingestion`, `embedding`, `rag`, `streaming_redis`, `mcp_agent`, and `config_db`\n");
        md.append("- **Top-K Cutoff**: `K = ").append(TOP_K).append("`\n");
        md.append("- **Execution Environment**: Real PostgreSQL 16 (`pgvector` HNSW cosine similarity + `tsvector` GIN full-text & exact identifier search) via Testcontainers\n");
        md.append("- **Embedding Backend Note**: Measured using `DeterministicTestEmbeddingModel` (768-dimensional trigram/token projection) for reproducible offline benchmarking without external API variance.\n\n");

        md.append("## 1. Retrieval Strategy Comparison (Chunk Size = 80 lines, No File-Path Headers)\n\n");
        appendResultsTable(md, strategyResults);

        md.append("\n## 2. Chunk Size Comparison (Hybrid RRF & Hybrid Rerank, No File-Path Headers)\n\n");
        appendResultsTable(md, chunkSizeResults);

        md.append("\n## 3. File-Path Header Comparison (Chunk Size = 80 lines)\n\n");
        appendResultsTable(md, headerResults);

        if (!strategyResults.isEmpty()) {
            EvaluationRunResult baseline = strategyResults.getLast();
            md.append("\n## 4. Per-Category Breakdown (").append(baseline.label()).append(")\n\n");
            md.append("| Category | Questions | Hit@5 | MRR@5 | Avg Keyword Coverage | Avg Latency (ms) | Avg Tokens/Query |\n");
            md.append("|---|---:|---:|---:|---:|---:|---:|\n");

            Map<String, List<QuestionOutcome>> byCat = new LinkedHashMap<>();
            for (QuestionOutcome o : baseline.perQuestion()) {
                byCat.computeIfAbsent(o.category(), k -> new ArrayList<>()).add(o);
            }
            for (Map.Entry<String, List<QuestionOutcome>> entry : byCat.entrySet()) {
                List<QuestionOutcome> list = entry.getValue();
                double h5 = list.stream().filter(o -> o.firstRelevantRank() > 0).count() / (double) list.size();
                double mrr = list.stream().mapToDouble(o -> o.firstRelevantRank() > 0 ? 1.0 / o.firstRelevantRank() : 0.0).average().orElse(0.0);
                double kw = list.stream().mapToDouble(QuestionOutcome::keywordCoverage).average().orElse(0.0);
                double lat = list.stream().mapToDouble(QuestionOutcome::latencyMs).average().orElse(0.0);
                double tok = list.stream().mapToDouble(QuestionOutcome::totalTokens).average().orElse(0.0);
                md.append(String.format(Locale.US,
                        "| `%s` | %d | %.1f%% | %.4f | %.1f%% | %.2f | %.1f |\n",
                        entry.getKey(), list.size(), h5 * 100.0, mrr, kw * 100.0, lat, tok));
            }
        }

        return md.toString();
    }

    private void appendResultsTable(StringBuilder md, List<EvaluationRunResult> results) {
        md.append("| Experiment | Strategy | Chunk Lines | File Headers | Indexed Chunks | Hit@1 | Hit@5 | MRR@5 | Keyword Coverage | Avg Latency (ms) | Avg Tokens/Query | Total Tokens |\n");
        md.append("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (EvaluationRunResult r : results) {
            md.append(String.format(Locale.US,
                    "| %s | `%s` | %d | %s | %d | %.1f%% | %.1f%% | %.4f | %.1f%% | %.2f | %.1f | %d |\n",
                    r.label(),
                    r.strategy().name(),
                    r.chunkSizeLines(),
                    r.filePathHeaders() ? "Yes" : "No",
                    r.totalChunks(),
                    r.hitAt1() * 100.0,
                    r.hitAtK() * 100.0,
                    r.mrr(),
                    r.avgKeywordCoverage() * 100.0,
                    r.avgLatencyMs(),
                    r.avgTokensPerQuery(),
                    r.totalTokens()));
        }
    }

    private int findFirstRelevantRank(List<RetrievedChunk> results, List<String> expectedPaths) {
        if (results == null || expectedPaths == null || expectedPaths.isEmpty()) {
            return 0;
        }
        for (int i = 0; i < results.size(); i++) {
            String path = results.get(i).filePath();
            if (expectedPaths.contains(path)) {
                return i + 1;
            }
        }
        return 0;
    }

    private double computeKeywordCoverage(List<RetrievedChunk> results, List<String> expectedKeywords) {
        if (expectedKeywords == null || expectedKeywords.isEmpty()) {
            return 1.0;
        }
        StringBuilder corpusText = new StringBuilder();
        for (RetrievedChunk chunk : results) {
            corpusText.append(chunk.filePath()).append('\n').append(chunk.content()).append('\n');
        }
        String combinedLower = corpusText.toString().toLowerCase(Locale.ROOT);
        int matched = 0;
        for (String kw : expectedKeywords) {
            if (combinedLower.contains(kw.toLowerCase(Locale.ROOT))) {
                matched++;
            }
        }
        return (double) matched / expectedKeywords.size();
    }

    public record GoldenQuestion(
            String id,
            String category,
            String question,
            List<String> expectedFilePaths,
            List<String> expectedKeywords
    ) {
    }

    public record IndexStats(int totalFiles, int totalChunks, int embeddedUniqueTexts) {
    }

    public record QuestionOutcome(
            String id,
            String category,
            int firstRelevantRank,
            double keywordCoverage,
            double latencyMs,
            long totalTokens
    ) {
    }

    public record EvaluationRunResult(
            String label,
            RetrievalStrategy strategy,
            int chunkSizeLines,
            boolean filePathHeaders,
            int totalFiles,
            int totalChunks,
            int questionCount,
            double hitAt1,
            double hitAtK,
            double mrr,
            double avgKeywordCoverage,
            double avgLatencyMs,
            double avgTokensPerQuery,
            long totalTokens,
            List<QuestionOutcome> perQuestion
    ) {
    }
}
