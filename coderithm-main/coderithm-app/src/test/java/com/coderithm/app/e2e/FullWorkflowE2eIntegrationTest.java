package com.coderithm.app.e2e;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.agent.api.dto.AgentRequest;
import com.coderithm.app.agent.api.dto.AgentResponse;
import com.coderithm.app.agent.api.dto.PendingActionResponse;
import com.coderithm.app.agent.api.dto.ToolAuditLogResponse;
import com.coderithm.app.agent.domain.AgentRoute;
import com.coderithm.app.agent.domain.PendingActionStatus;
import com.coderithm.app.agent.repository.PendingActionRepository;
import com.coderithm.app.agent.repository.ToolAuditLogRepository;
import com.coderithm.app.agent.service.McpClientService;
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
import com.coderithm.app.rag.api.dto.ConversationDetailResponse;
import com.coderithm.app.rag.api.dto.RetrievedChunkResponse;
import com.coderithm.app.rag.repository.ChatConversationRepository;
import com.coderithm.app.rag.repository.ChatMessageRepository;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import com.coderithm.mcp.CoderithmMcpServerApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@Import(IngestionIntegrationTest.LocalGitResolverConfig.class)
@TestPropertySource(properties = {
        "coderithm.ingestion.workspace-dir=${java.io.tmpdir}/coderithm-e2e-ws-${random.uuid}"
})
class FullWorkflowE2eIntegrationTest extends AbstractIntegrationTest {

    private static final AtomicInteger CREATED_ISSUES = new AtomicInteger();
    private static HttpServer githubStub;
    private static ConfigurableApplicationContext mcpContext;
    private static int mcpPort;
    private static McpClientService sharedMcpClientService;

    @LocalServerPort
    private int port;

    @TempDir
    Path tempDir;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private McpClientService mcpClientService;

    @Autowired
    private IngestionIntegrationTest.LocalGitResolverConfig.RoutingTargetResolver targetResolver;

    @Autowired
    private DeterministicTestEmbeddingModel embeddingModel;

    @Autowired
    private DeterministicTestChatModel chatModel;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private ToolAuditLogRepository auditLogRepository;

    @Autowired
    private PendingActionRepository pendingActionRepository;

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

    private final HttpClient httpClient = HttpClient.newHttpClient();

    @BeforeAll
    static void startGitHubStub() throws IOException {
        githubStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        githubStub.createContext("/repos/acme/e2e-demo/issues", exchange -> {
            byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
            String body = new String(bodyBytes, StandardCharsets.UTF_8);
            if ("POST".equalsIgnoreCase(exchange.getRequestMethod()) && body.contains("Follow up issue")) {
                CREATED_ISSUES.incrementAndGet();
                byte[] resp = """
                        {"number":303,"title":"Follow up issue","state":"open",
                         "html_url":"https://github.com/acme/e2e-demo/issues/303"}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(201, resp.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(resp);
                }
            } else {
                exchange.sendResponseHeaders(405, -1);
            }
        });
        githubStub.start();
    }

    private static synchronized void ensureMcpServerStarted() {
        if (mcpContext != null) {
            return;
        }
        mcpContext = new SpringApplicationBuilder(CoderithmMcpServerApplication.class)
                .web(WebApplicationType.SERVLET)
                .run(
                        "--spring.main.banner-mode=off",
                        "--spring.autoconfigure.exclude="
                                + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.security.servlet.SecurityAutoConfiguration,"
                                + "org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration,"
                                + "org.springframework.boot.actuate.autoconfigure.security.servlet.ManagementWebSecurityAutoConfiguration,"
                                + "org.springframework.ai.mcp.client.autoconfigure.McpClientAutoConfiguration,"
                                + "org.springframework.ai.mcp.client.autoconfigure.SseHttpClientTransportAutoConfiguration,"
                                + "org.springframework.ai.mcp.client.autoconfigure.McpToolCallbackAutoConfiguration",
                        "--server.port=0",
                        "--server.shutdown=immediate",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=coderithm_readonly",
                        "--spring.datasource.password=coderithm_readonly",
                        "--spring.datasource.hikari.read-only=true",
                        "--spring.ai.mcp.server.enabled=true",
                        "--spring.ai.mcp.server.sse-endpoint=/sse",
                        "--spring.ai.mcp.server.sse-message-endpoint=/mcp/message",
                        "--coderithm.mcp.github.base-url=http://localhost:" + githubStub.getAddress().getPort(),
                        "--coderithm.mcp.github.token=e2e-test-github-token",
                        "--coderithm.mcp.github.connect-timeout-seconds=10",
                        "--coderithm.mcp.github.read-timeout-seconds=20",
                        "--coderithm.mcp.sql.statement-timeout-ms=3000",
                        "--coderithm.mcp.sql.max-rows=50"
                );
        mcpPort = Integer.parseInt(mcpContext.getEnvironment().getProperty("local.server.port"));
    }

    @AfterAll
    static void stopServers() {
        if (sharedMcpClientService != null) {
            sharedMcpClientService.resetConnection();
            sharedMcpClientService = null;
        }
        if (mcpContext != null) {
            mcpContext.close();
            mcpContext = null;
        }
        if (githubStub != null) {
            githubStub.stop(0);
        }
    }

    @BeforeEach
    void resetState() {
        ensureMcpServerStarted();
        sharedMcpClientService = mcpClientService;
        targetResolver.clear();
        embeddingModel.reset();
        chatModel.reset();
        CREATED_ISSUES.set(0);
        mcpClientService.setServerUrlOverride("http://localhost:" + mcpPort);

        var connFactory = stringRedisTemplate.getConnectionFactory();
        if (connFactory != null) {
            try (var conn = connFactory.getConnection()) {
                conn.serverCommands().flushDb();
            }
        }
        auditLogRepository.deleteAll();
        pendingActionRepository.deleteAll();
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
    void verifiesCompleteEndToEndProductWorkflow() throws Exception {
        Path repoDir = tempDir.resolve("e2e-demo");
        Files.createDirectories(repoDir.resolve("src/main/java/com/acme"));
        try (Git git = Git.init().setDirectory(repoDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repoDir.resolve("src/main/java/com/acme/TokenVerifier.java"), """
                    package com.acme;
                    public class TokenVerifier {
                        public boolean verifySignature(String jwt) {
                            return jwt != null && jwt.contains(".");
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Init e2e demo repo").setAuthor("Dev", "dev@coderithm.io").call();
        }

        // 1. Register
        ResponseEntity<AuthResponse> regResp = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest("e2e@coderithm.io", "SecurePass123", "E2E Engineer"),
                AuthResponse.class);
        assertThat(regResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        // 2. Login
        ResponseEntity<AuthResponse> loginResp = restTemplate.postForEntity(
                "/api/auth/login",
                new LoginRequest("e2e@coderithm.io", "SecurePass123"),
                AuthResponse.class);
        assertThat(loginResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String token = loginResp.getBody().accessToken();

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setContentType(MediaType.APPLICATION_JSON);

        // 3. Connect GitHub repository
        String githubUrl = "https://github.com/acme/e2e-demo";
        targetResolver.register(githubUrl, repoDir.toUri().toString());
        ResponseEntity<RepoResponse> repoResp = restTemplate.postForEntity(
                "/api/repos",
                new HttpEntity<>(new CreateRepoRequest(githubUrl, "acme/e2e-demo", "main", "E2E repo"), headers),
                RepoResponse.class);
        assertThat(repoResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID repoId = repoResp.getBody().id();

        // 4. Index repository
        ResponseEntity<IngestionJobResponse> startIngest = restTemplate.postForEntity(
                "/api/repos/" + repoId + "/ingest", new HttpEntity<>(headers), IngestionJobResponse.class);
        assertThat(startIngest.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        IngestionJobResponse completed = awaitIngestion(repoId, headers);
        assertThat(completed.status()).isEqualTo(IngestionJobStatus.COMPLETED);
        assertThat(completed.chunksCreated()).isPositive();

        // 5. Ask code-related question over SSE -> Receive cited answer + retrieved chunks + debug telemetry
        HttpRequest sseReq = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/chat"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .header(HttpHeaders.ACCEPT, MediaType.TEXT_EVENT_STREAM_VALUE)
                .POST(HttpRequest.BodyPublishers.ofString(
                        "{\"repoId\":\"" + repoId + "\",\"question\":\"How does TokenVerifier verifySignature work?\"}"))
                .build();
        HttpResponse<String> sseResp = httpClient.send(sseReq, HttpResponse.BodyHandlers.ofString());
        assertThat(sseResp.statusCode()).isEqualTo(HttpStatus.OK.value());
        assertThat(sseResp.body()).contains("event:token").contains("event:citations").contains("event:done");
        assertThat(sseResp.body()).contains("TokenVerifier.java").contains("HYBRID_RRF");

        // Extract conversationId and chunkId to verify Conversation History + Clickable Citation Snippet Endpoint
        List<com.coderithm.app.rag.api.dto.ConversationSummaryResponse> convList = restTemplate.exchange(
                "/api/repos/" + repoId + "/conversations",
                HttpMethod.GET,
                new HttpEntity<>(headers),
                new ParameterizedTypeReference<List<com.coderithm.app.rag.api.dto.ConversationSummaryResponse>>() {
                }).getBody();
        assertThat(convList).hasSize(1);
        UUID convId = convList.getFirst().id();

        ConversationDetailResponse convDetail = restTemplate.exchange(
                "/api/repos/" + repoId + "/conversations/" + convId,
                HttpMethod.GET,
                new HttpEntity<>(headers),
                ConversationDetailResponse.class).getBody();
        assertThat(convDetail.messages()).hasSize(2);
        UUID citedChunkId = convDetail.messages().getLast().citations().getFirst().chunkId();

        ResponseEntity<RetrievedChunkResponse> snippetResp = restTemplate.exchange(
                "/api/repos/" + repoId + "/chunks/" + citedChunkId,
                HttpMethod.GET,
                new HttpEntity<>(headers),
                RetrievedChunkResponse.class);
        assertThat(snippetResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(snippetResp.getBody().content()).contains("verifySignature");

        // 6. Request GitHub action (create_issue) -> Review proposed pending action
        ResponseEntity<AgentResponse> agentResp = restTemplate.postForEntity(
                "/api/agent",
                new HttpEntity<>(new AgentRequest(
                        repoId, "Please create an issue to track adding tests for TokenVerifier", convId, AgentRoute.ACTION, null, null),
                        headers),
                AgentResponse.class);
        assertThat(agentResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(agentResp.getBody().pendingActions()).hasSize(1);
        assertThat(CREATED_ISSUES.get()).isZero();

        UUID actionId = agentResp.getBody().pendingActions().getFirst().id();
        PendingActionResponse reviewed = restTemplate.exchange(
                "/api/agent/actions/" + actionId,
                HttpMethod.GET,
                new HttpEntity<>(headers),
                PendingActionResponse.class).getBody();
        assertThat(reviewed.status()).isEqualTo(PendingActionStatus.PENDING);

        // 7. Confirm action -> Verify GitHub result + audit log
        ResponseEntity<PendingActionResponse> confirmResp = restTemplate.postForEntity(
                "/api/agent/actions/" + actionId + "/confirm",
                new HttpEntity<>(headers),
                PendingActionResponse.class);
        assertThat(confirmResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(confirmResp.getBody().status()).isEqualTo(PendingActionStatus.EXECUTED);
        assertThat(confirmResp.getBody().result().get("url"))
                .isEqualTo("https://github.com/acme/e2e-demo/issues/303");
        assertThat(CREATED_ISSUES.get()).isEqualTo(1);

        List<ToolAuditLogResponse> auditLogs = restTemplate.exchange(
                "/api/agent/audit-logs?repoId=" + repoId,
                HttpMethod.GET,
                new HttpEntity<>(headers),
                new ParameterizedTypeReference<List<ToolAuditLogResponse>>() {
                }).getBody();
        assertThat(auditLogs).anyMatch(log -> "create_issue".equals(log.toolName()));
    }

    private IngestionJobResponse awaitIngestion(UUID repoId, HttpHeaders headers) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000L;
        while (System.currentTimeMillis() < deadline) {
            ResponseEntity<IngestionJobResponse> resp = restTemplate.exchange(
                    "/api/repos/" + repoId + "/status", HttpMethod.GET, new HttpEntity<>(headers), IngestionJobResponse.class);
            if (resp.getBody() != null && (resp.getBody().status() == IngestionJobStatus.COMPLETED
                    || resp.getBody().status() == IngestionJobStatus.FAILED)) {
                return resp.getBody();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out awaiting ingestion");
    }
}
