package com.coderithm.app.eval;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.embedding.DeterministicTestEmbeddingModel;
import com.coderithm.app.embedding.service.EmbeddingService;
import com.coderithm.app.eval.RetrievalEvaluationHarness.EvaluationRunResult;
import com.coderithm.app.eval.RetrievalEvaluationHarness.GoldenQuestion;
import com.coderithm.app.eval.RetrievalEvaluationHarness.IndexStats;
import com.coderithm.app.ingestion.config.IngestionProperties;
import com.coderithm.app.ingestion.repository.CodeChunkRepository;
import com.coderithm.app.ingestion.repository.IndexedFileRepository;
import com.coderithm.app.ingestion.repository.IngestionJobRepository;
import com.coderithm.app.ingestion.service.IngestionPersistenceService;
import com.coderithm.app.rag.repository.ChatConversationRepository;
import com.coderithm.app.rag.repository.ChatMessageRepository;
import com.coderithm.app.rag.service.HybridRetrievalService;
import com.coderithm.app.rag.service.HybridRetrievalService.RetrievalStrategy;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RetrievalEvaluationHarnessTest extends AbstractIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private IngestionPersistenceService persistenceService;

    @Autowired
    private EmbeddingService embeddingService;

    @Autowired
    private HybridRetrievalService retrievalService;

    @Autowired
    private IngestionProperties ingestionProperties;

    @Autowired
    private DeterministicTestEmbeddingModel embeddingModel;

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private ChatConversationRepository chatConversationRepository;

    @Autowired
    private CodeChunkRepository codeChunkRepository;

    @Autowired
    private IndexedFileRepository indexedFileRepository;

    @Autowired
    private IngestionJobRepository jobRepository;

    @Autowired
    private RepoJpaRepository repoJpaRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    void cleanUp() {
        embeddingModel.reset();
        chatMessageRepository.deleteAll();
        chatConversationRepository.deleteAll();
        codeChunkRepository.deleteAll();
        indexedFileRepository.deleteAll();
        jobRepository.deleteAll();
        repoJpaRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void executesGoldenDatasetBenchmarksAndGeneratesRealEvaluationReport() throws Exception {
        RetrievalEvaluationHarness harness = new RetrievalEvaluationHarness(
                objectMapper, persistenceService, embeddingService, retrievalService, ingestionProperties);

        List<GoldenQuestion> questions = harness.loadGoldenDataset();
        assertThat(questions).hasSizeBetween(30, 50);

        ResponseEntity<AuthResponse> authResp = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest("eval-runner@coderithm.io", "SecurePass123", "Eval Runner"),
                AuthResponse.class);
        assertThat(authResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        AuthResponse owner = authResp.getBody();
        assertThat(owner).isNotNull();

        UUID ownerId = owner.user().id();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(owner.accessToken());
        headers.setContentType(MediaType.APPLICATION_JSON);

        // Baseline index: chunk size = 80, no file-path headers
        UUID repoBaseId = registerEvalRepo("https://github.com/acme/eval-base-80", headers);
        IndexStats base80Stats = harness.indexCorpus(repoBaseId, 80, false);

        EvaluationRunResult vectorOnly = harness.evaluate(
                "Vector-Only Baseline", repoBaseId, ownerId, questions, RetrievalStrategy.VECTOR_ONLY, 80, false, base80Stats);
        EvaluationRunResult hybridRrf = harness.evaluate(
                "Hybrid + RRF", repoBaseId, ownerId, questions, RetrievalStrategy.HYBRID_RRF, 80, false, base80Stats);
        EvaluationRunResult hybridRerank = harness.evaluate(
                "Hybrid + Reranking", repoBaseId, ownerId, questions, RetrievalStrategy.HYBRID_RERANK, 80, false, base80Stats);

        // Chunk size comparisons: 40 lines, 80 lines, 120 lines (no file-path headers)
        UUID repo40Id = registerEvalRepo("https://github.com/acme/eval-chunk-40", headers);
        IndexStats chunk40Stats = harness.indexCorpus(repo40Id, 40, false);
        EvaluationRunResult chunk40Rrf = harness.evaluate(
                "Chunk Size 40L (RRF)", repo40Id, ownerId, questions, RetrievalStrategy.HYBRID_RRF, 40, false, chunk40Stats);
        EvaluationRunResult chunk40Rerank = harness.evaluate(
                "Chunk Size 40L (Rerank)", repo40Id, ownerId, questions, RetrievalStrategy.HYBRID_RERANK, 40, false, chunk40Stats);

        UUID repo120Id = registerEvalRepo("https://github.com/acme/eval-chunk-120", headers);
        IndexStats chunk120Stats = harness.indexCorpus(repo120Id, 120, false);
        EvaluationRunResult chunk120Rrf = harness.evaluate(
                "Chunk Size 120L (RRF)", repo120Id, ownerId, questions, RetrievalStrategy.HYBRID_RRF, 120, false, chunk120Stats);
        EvaluationRunResult chunk120Rerank = harness.evaluate(
                "Chunk Size 120L (Rerank)", repo120Id, ownerId, questions, RetrievalStrategy.HYBRID_RERANK, 120, false, chunk120Stats);

        // File-path header comparisons: with vs without headers at chunk size = 80
        UUID repoHeadersId = registerEvalRepo("https://github.com/acme/eval-headers-80", headers);
        IndexStats headers80Stats = harness.indexCorpus(repoHeadersId, 80, true);
        EvaluationRunResult vectorWithHeaders = harness.evaluate(
                "Vector-Only + File Headers", repoHeadersId, ownerId, questions, RetrievalStrategy.VECTOR_ONLY, 80, true, headers80Stats);
        EvaluationRunResult hybridRrfWithHeaders = harness.evaluate(
                "Hybrid + RRF + File Headers", repoHeadersId, ownerId, questions, RetrievalStrategy.HYBRID_RRF, 80, true, headers80Stats);
        EvaluationRunResult hybridRerankWithHeaders = harness.evaluate(
                "Hybrid + Rerank + File Headers", repoHeadersId, ownerId, questions, RetrievalStrategy.HYBRID_RERANK, 80, true, headers80Stats);

        List<EvaluationRunResult> strategyResults = List.of(vectorOnly, hybridRrf, hybridRerank);
        List<EvaluationRunResult> chunkSizeResults = List.of(
                chunk40Rrf, hybridRrf, chunk120Rrf, chunk40Rerank, hybridRerank, chunk120Rerank);
        List<EvaluationRunResult> headerResults = List.of(
                vectorOnly, vectorWithHeaders, hybridRrf, hybridRrfWithHeaders, hybridRerank, hybridRerankWithHeaders);

        List<EvaluationRunResult> allRuns = new ArrayList<>();
        allRuns.addAll(strategyResults);
        allRuns.addAll(chunkSizeResults);
        allRuns.addAll(headerResults);

        for (EvaluationRunResult run : allRuns) {
            assertThat(run.questionCount()).isEqualTo(questions.size());
            assertThat(run.hitAt1()).isBetween(0.0, 1.0);
            assertThat(run.hitAtK()).isBetween(0.0, 1.0);
            assertThat(run.mrr()).isBetween(0.0, 1.0);
            assertThat(run.avgKeywordCoverage()).isBetween(0.0, 1.0);
            assertThat(run.avgLatencyMs()).isPositive();
            assertThat(run.totalTokens()).isPositive();
        }

        // Different chunk sizes must genuinely alter chunk counts on larger corpus files
        assertThat(chunk40Stats.totalChunks()).isGreaterThan(chunk120Stats.totalChunks());
        // Hybrid fusion should maintain or beat vector-only Hit@5 and MRR
        assertThat(hybridRrf.hitAtK()).isGreaterThanOrEqualTo(vectorOnly.hitAtK());
        assertThat(hybridRerank.mrr()).isGreaterThanOrEqualTo(vectorOnly.mrr());

        String markdownReport = harness.renderMarkdownReport(
                strategyResults, chunkSizeResults, headerResults, questions.size());

        Path reportPath = resolveReportOutputPath();
        Files.createDirectories(reportPath.getParent());
        Files.writeString(reportPath, markdownReport);

        assertThat(Files.exists(reportPath)).isTrue();
        assertThat(Files.readString(reportPath))
                .contains("# Coderithm RAG Retrieval Evaluation Report")
                .contains("Vector-Only Baseline")
                .contains("Hybrid + RRF")
                .contains("Hybrid + Reranking")
                .contains("Chunk Size 40L")
                .contains("Chunk Size 120L")
                .contains("Hybrid + Rerank + File Headers");
    }

    private UUID registerEvalRepo(String githubUrl, HttpHeaders headers) {
        ResponseEntity<RepoResponse> resp = restTemplate.postForEntity(
                "/api/repos",
                new HttpEntity<>(new CreateRepoRequest(githubUrl, null, "main", "Evaluation corpus"), headers),
                RepoResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody().id();
    }

    private Path resolveReportOutputPath() {
        Path directDocs = Path.of("docs");
        if (Files.isDirectory(directDocs)) {
            return directDocs.resolve("EVALUATION_REPORT.md");
        }
        return Path.of("..", "docs").toAbsolutePath().normalize().resolve("EVALUATION_REPORT.md");
    }
}
