package com.coderithm.app.observability;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.agent.domain.ToolAuditActionType;
import com.coderithm.app.agent.domain.ToolAuditOutcome;
import com.coderithm.app.agent.service.ToolAuditService;
import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.LoginRequest;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.embedding.DeterministicTestEmbeddingModel;
import com.coderithm.app.ingestion.IngestionIntegrationTest;
import com.coderithm.app.ingestion.api.dto.IngestionJobResponse;
import com.coderithm.app.ingestion.domain.IngestionJobStatus;
import com.coderithm.app.ingestion.repository.CodeChunkRepository;
import com.coderithm.app.ingestion.repository.IndexedFileRepository;
import com.coderithm.app.ingestion.repository.IngestionJobRepository;
import com.coderithm.app.rag.DeterministicTestChatModel;
import com.coderithm.app.rag.api.dto.RagChatRequest;
import com.coderithm.app.rag.api.dto.RagChatResponse;
import com.coderithm.app.rag.repository.ChatConversationRepository;
import com.coderithm.app.rag.repository.ChatMessageRepository;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@AutoConfigureObservability
@Import(IngestionIntegrationTest.LocalGitResolverConfig.class)
@TestPropertySource(properties = {
        "coderithm.ingestion.workspace-dir=${java.io.tmpdir}/coderithm-obs-ws-${random.uuid}",
        "coderithm.security.auth-rate-limit.capacity=3",
        "coderithm.security.auth-rate-limit.refill-tokens=3",
        "coderithm.security.auth-rate-limit.refill-period-seconds=60"
})
class ObservabilityIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    Path tempDir;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private IngestionIntegrationTest.LocalGitResolverConfig.RoutingTargetResolver targetResolver;

    @Autowired
    private DeterministicTestEmbeddingModel embeddingModel;

    @Autowired
    private DeterministicTestChatModel chatModel;

    @Autowired
    private CoderithmMetrics coderithmMetrics;

    @Autowired
    private ToolAuditService toolAuditService;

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

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @BeforeEach
    void cleanUp() {
        targetResolver.clear();
        embeddingModel.reset();
        chatModel.reset();
        var connFactory = stringRedisTemplate.getConnectionFactory();
        if (connFactory != null) {
            try (var conn = connFactory.getConnection()) {
                conn.serverCommands().flushDb();
            }
        }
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
    void exposesPrometheusMetricsForLatencyTokensCacheIngestionMcpAndRateLimits() throws Exception {
        Path repoDir = tempDir.resolve("obs-sample-repo");
        Files.createDirectories(repoDir.resolve("src/main/java/com/obs"));
        try (Git git = Git.init().setDirectory(repoDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repoDir.resolve("src/main/java/com/obs/PaymentProcessor.java"), """
                    package com.obs;
                    public class PaymentProcessor {
                        public boolean authorizeCharge(String customerId, long cents) {
                            return cents > 0 && customerId != null && !customerId.isBlank();
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Add payment processor").setAuthor("Obs", "obs@coderithm.io").call();
        }

        // Trigger registration, repository creation, and ingestion (embedding + ingestion metrics)
        AuthResponse user = registerUser("obs-user@coderithm.io", "Obs User");
        HttpHeaders headers = bearerHeaders(user.accessToken());

        String githubUrl = "https://github.com/acme/obs-sample";
        targetResolver.register(githubUrl, repoDir.toUri().toString());
        ResponseEntity<RepoResponse> repoResp = restTemplate.postForEntity(
                "/api/repos",
                new HttpEntity<>(new CreateRepoRequest(githubUrl, null, "main", "Obs test repo"), headers),
                RepoResponse.class);
        assertThat(repoResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID repoId = repoResp.getBody().id();

        ingestAndWait(repoId, headers);

        // Trigger a failed ingestion to populate ingestion failure metrics
        ResponseEntity<RepoResponse> badRepoResp = restTemplate.postForEntity(
                "/api/repos",
                new HttpEntity<>(new CreateRepoRequest("https://github.com/acme/missing-obs-repo", null, "main", "Fail test"), headers),
                RepoResponse.class);
        targetResolver.register("https://github.com/acme/missing-obs-repo", "file:///nonexistent/missing-repo");
        restTemplate.postForEntity("/api/repos/" + badRepoResp.getBody().id() + "/ingest", new HttpEntity<>(headers), IngestionJobResponse.class);
        Thread.sleep(400);

        // Trigger RAG chat twice to observe retrieval latency, LLM latency/tokens, cache miss + cache hit
        RagChatRequest question = new RagChatRequest("How does PaymentProcessor authorizeCharge work?", null, null, null);
        ResponseEntity<RagChatResponse> missResp = restTemplate.postForEntity(
                "/api/repos/" + repoId + "/chat", new HttpEntity<>(question, headers), RagChatResponse.class);
        assertThat(missResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<RagChatResponse> hitResp = restTemplate.postForEntity(
                "/api/repos/" + repoId + "/chat", new HttpEntity<>(question, headers), RagChatResponse.class);
        assertThat(hitResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        // Record MCP execution metric via central metrics + audit path
        coderithmMetrics.recordMcpToolExecution("repo_stats", "read", "success", 2_500_000L);
        toolAuditService.record(user.user().id(), repoId, null, "repo_stats",
                ToolAuditActionType.READ, Map.of("repoId", repoId.toString()),
                ToolAuditOutcome.SUCCESS, "ok", null, 2L);

        // Trigger auth rate-limit rejections (capacity = 3)
        HttpHeaders rateIp = new HttpHeaders();
        rateIp.set("X-Forwarded-For", "203.0.113.77");
        for (int i = 0; i < 4; i++) {
            restTemplate.postForEntity(
                    "/api/auth/login",
                    new HttpEntity<>(new LoginRequest("nobody@coderithm.io", "BadPass123"), rateIp),
                    String.class);
        }

        // Check Actuator health & Prometheus scrape endpoint
        ResponseEntity<String> healthResp = restTemplate.getForEntity("/actuator/health", String.class);
        assertThat(healthResp.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> prometheusResp = restTemplate.getForEntity("/actuator/prometheus", String.class);
        assertThat(prometheusResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String scrapeText = prometheusResp.getBody();
        assertThat(scrapeText).isNotBlank();

        assertThat(scrapeText)
                .contains("http_server_requests_seconds")
                .contains("coderithm_rag_retrieval_latency_seconds")
                .contains("coderithm_llm_latency_seconds")
                .contains("coderithm_embedding_latency_seconds")
                .contains("coderithm_llm_tokens_total")
                .contains("coderithm_embedding_tokens_total")
                .contains("coderithm_rag_cache_hits_total")
                .contains("coderithm_rag_cache_misses_total")
                .contains("coderithm_rag_cache_hit_ratio")
                .contains("coderithm_ingestion_jobs_total")
                .contains("coderithm_ingestion_failures_total")
                .contains("coderithm_mcp_tool_executions_total")
                .contains("coderithm_mcp_tool_latency_seconds")
                .contains("coderithm_rate_limit_rejections_total");

        // Validate Grafana dashboard JSON and Prometheus scrape config exist and parse cleanly
        Path repoRoot = Path.of("..").toAbsolutePath().normalize();
        Path grafanaDashboard = Files.exists(repoRoot.resolve("monitoring/grafana/dashboards/coderithm-observability.json"))
                ? repoRoot.resolve("monitoring/grafana/dashboards/coderithm-observability.json")
                : Path.of("monitoring/grafana/dashboards/coderithm-observability.json");
        assertThat(Files.exists(grafanaDashboard)).isTrue();
        JsonNode dashboardNode = objectMapper.readTree(Files.readString(grafanaDashboard));
        assertThat(dashboardNode.path("panels").size()).isGreaterThanOrEqualTo(9);
    }

    private AuthResponse registerUser(String email, String fullName) {
        ResponseEntity<AuthResponse> resp = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest(email, "SecurePass123", fullName),
                AuthResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private void ingestAndWait(UUID repoId, HttpHeaders headers) throws InterruptedException {
        ResponseEntity<IngestionJobResponse> start = restTemplate.postForEntity(
                "/api/repos/" + repoId + "/ingest", new HttpEntity<>(headers), IngestionJobResponse.class);
        assertThat(start.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            ResponseEntity<IngestionJobResponse> status = restTemplate.exchange(
                    "/api/repos/" + repoId + "/status", HttpMethod.GET, new HttpEntity<>(headers), IngestionJobResponse.class);
            if (status.getBody() != null && status.getBody().status() == IngestionJobStatus.COMPLETED) {
                return;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for ingestion");
    }

    private HttpHeaders bearerHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }
}
