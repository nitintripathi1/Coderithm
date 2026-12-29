package com.coderithm.app.rag;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.AuthResponse;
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
import com.coderithm.app.rag.api.dto.HybridSearchRequest;
import com.coderithm.app.rag.api.dto.RetrievedChunkResponse;
import com.coderithm.app.rag.repository.ChatConversationRepository;
import com.coderithm.app.rag.repository.ChatMessageRepository;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

@Import(IngestionIntegrationTest.LocalGitResolverConfig.class)
@TestPropertySource(properties = {
        "coderithm.ingestion.workspace-dir=${java.io.tmpdir}/coderithm-hybrid-ws-${random.uuid}"
})
class HybridRetrievalIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    Path tempDir;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private IngestionIntegrationTest.LocalGitResolverConfig.RoutingTargetResolver targetResolver;

    @Autowired
    private DeterministicTestEmbeddingModel embeddingModel;

    @Autowired
    private DeterministicTestChatModel chatModel;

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
        targetResolver.clear();
        embeddingModel.reset();
        chatModel.reset();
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
    void supportsExactIdentifierMatchingFilePathSearchRrfScoringMetadataFiltersAndRepoIsolation() throws Exception {
        Path repoADir = tempDir.resolve("repo-a");
        Files.createDirectories(repoADir.resolve("src/main/java/com/example/auth"));
        Files.createDirectories(repoADir.resolve("src/main/java/com/example/repo"));
        Files.createDirectories(repoADir.resolve("src/main/java/com/example/billing"));
        Files.createDirectories(repoADir.resolve("src/main/resources"));
        Files.createDirectories(repoADir.resolve("docs"));

        try (Git git = Git.init().setDirectory(repoADir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repoADir.resolve("src/main/java/com/example/auth/JwtAuthenticationFilter.java"), """
                    package com.example.auth;
                    public class JwtAuthenticationFilter {
                        private final JwtTokenVerifier tokenVerifier;
                        public JwtAuthenticationFilter(JwtTokenVerifier tokenVerifier) {
                            this.tokenVerifier = tokenVerifier;
                        }
                        public boolean authenticateBearerToken(String header) {
                            return tokenVerifier.verifySignatureAndClaims(header);
                        }
                    }
                    """);
            Files.writeString(repoADir.resolve("src/main/java/com/example/repo/RepoOwnershipService.java"), """
                    package com.example.repo;
                    public class RepoOwnershipService {
                        private final RepoRepository repoRepository;
                        private final AuditLogger auditLogger;
                        public RepoOwnershipService(RepoRepository repoRepository, AuditLogger auditLogger) {
                            this.repoRepository = repoRepository;
                            this.auditLogger = auditLogger;
                        }
                        public String findOwnedRepoOrThrow(String repoId, String userId) {
                            auditLogger.recordAccess(repoId, userId);
                            return repoRepository.loadOwned(repoId, userId);
                        }
                    }
                    """);
            Files.writeString(repoADir.resolve("src/main/java/com/example/billing/SubscriptionEntity.java"), """
                    package com.example.billing;
                    import jakarta.persistence.Entity;
                    import jakarta.persistence.Table;
                    @Entity
                    @Table(name = "subscriptions")
                    public class SubscriptionEntity {
                        private String planTier;
                        private String billingCycle;
                    }
                    """);
            Files.writeString(repoADir.resolve("src/main/resources/application.yml"), """
                    server:
                      port: 8080
                    spring:
                      datasource:
                        hikari:
                          maximum-pool-size: 20
                    coderithm:
                      ai:
                        chat:
                          model: llama-3.3-70b-versatile
                    """);
            Files.writeString(repoADir.resolve("docs/ARCHITECTURE.md"), """
                    # System Architecture Notes
                    Services communicate over PostgreSQL and Redis.
                    """);
            Files.writeString(repoADir.resolve("docs/OPERATIONS.md"), """
                    # Operations Runbook
                    Health checks run against Actuator endpoints.
                    """);
            Files.writeString(repoADir.resolve("docs/SECURITY.md"), """
                    # Security Policy
                    Bearer tokens expire after 15 minutes.
                    """);

            git.add().addFilepattern(".").call();
            git.commit().setMessage("Initial hybrid test repo").setAuthor("Dev", "dev@coderithm.io").call();
        }

        Path repoBDir = tempDir.resolve("repo-b");
        Files.createDirectories(repoBDir.resolve("src/main/java/com/secret"));
        try (Git git = Git.init().setDirectory(repoBDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repoBDir.resolve("src/main/java/com/secret/SecretPartnerController.java"), """
                    package com.secret;
                    public class SecretPartnerController {
                        public String ultraSecretTenantKey() { return "TOP-SECRET-B"; }
                    }
                    """);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Secret tenant repo").setAuthor("Other", "other@coderithm.io").call();
        }

        AuthResponse userA = registerUser("hybrid-a@coderithm.io", "User A");
        AuthResponse userB = registerUser("hybrid-b@coderithm.io", "User B");

        String urlA = "https://github.com/acme/hybrid-a";
        String urlB = "https://github.com/acme/hybrid-b";
        targetResolver.register(urlA, repoADir.toUri().toString());
        targetResolver.register(urlB, repoBDir.toUri().toString());

        RepoResponse repoA = registerRepo(userA.accessToken(), urlA);
        RepoResponse repoB = registerRepo(userB.accessToken(), urlB);

        ingestAndWait(repoA.id(), userA.accessToken());
        ingestAndWait(repoB.id(), userB.accessToken());

        // 1. Default Top-5 cap across 7 chunks + exact RRF formula check
        ResponseEntity<List<RetrievedChunkResponse>> defaultResp = restTemplate.exchange(
                "/api/repos/" + repoA.id() + "/search",
                HttpMethod.POST,
                new HttpEntity<>(new HybridSearchRequest("findOwnedRepoOrThrow", null, null, null),
                        bearerHeaders(userA.accessToken())),
                new ParameterizedTypeReference<>() {
                });
        assertThat(defaultResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        List<RetrievedChunkResponse> idMatches = defaultResp.getBody();
        assertThat(idMatches).isNotNull().hasSize(5);
        assertThat(idMatches.getFirst().filePath())
                .isEqualTo("src/main/java/com/example/repo/RepoOwnershipService.java");
        assertThat(idMatches.getFirst().keywordRank()).isEqualTo(1);
        assertThat(idMatches.getFirst().vectorRank()).isNotNull();
        double expectedRrf = (1.0 / (60 + idMatches.getFirst().vectorRank()))
                + (1.0 / (60 + idMatches.getFirst().keywordRank()));
        assertThat(idMatches.getFirst().rrfScore()).isCloseTo(expectedRrf, within(1e-9));

        // 2. File path search ranks src/main/resources/application.yml first
        ResponseEntity<List<RetrievedChunkResponse>> pathResp = restTemplate.exchange(
                "/api/repos/" + repoA.id() + "/search",
                HttpMethod.POST,
                new HttpEntity<>(new HybridSearchRequest("src/main/resources/application.yml", null, null, 5),
                        bearerHeaders(userA.accessToken())),
                new ParameterizedTypeReference<>() {
                });
        assertThat(pathResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pathResp.getBody()).isNotEmpty();
        assertThat(pathResp.getBody().getFirst().filePath()).isEqualTo("src/main/resources/application.yml");

        // 3. Language + filePathPrefix metadata filtering
        ResponseEntity<List<RetrievedChunkResponse>> yamlResp = restTemplate.exchange(
                "/api/repos/" + repoA.id() + "/search",
                HttpMethod.POST,
                new HttpEntity<>(new HybridSearchRequest("maximum-pool-size model", "yaml", "src/main/resources/", 5),
                        bearerHeaders(userA.accessToken())),
                new ParameterizedTypeReference<>() {
                });
        assertThat(yamlResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(yamlResp.getBody()).hasSize(1);
        assertThat(yamlResp.getBody().getFirst().language()).isEqualTo("yaml");
        assertThat(yamlResp.getBody().getFirst().filePath()).startsWith("src/main/resources/");

        // 4. Repository isolation: searching Repo A for User B's exact secret identifier returns zero User B content
        ResponseEntity<List<RetrievedChunkResponse>> isolationResp = restTemplate.exchange(
                "/api/repos/" + repoA.id() + "/search",
                HttpMethod.POST,
                new HttpEntity<>(new HybridSearchRequest("ultraSecretTenantKey", null, null, 5),
                        bearerHeaders(userA.accessToken())),
                new ParameterizedTypeReference<>() {
                });
        assertThat(isolationResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(isolationResp.getBody()).noneMatch(c -> c.content().contains("ultraSecretTenantKey"));

        // 5. Cross-user ownership enforcement -> 403 Forbidden; Unauthenticated -> 401 Unauthorized; Blank query -> 400
        ResponseEntity<String> forbiddenResp = restTemplate.exchange(
                "/api/repos/" + repoB.id() + "/search",
                HttpMethod.POST,
                new HttpEntity<>(new HybridSearchRequest("ultraSecretTenantKey", null, null, 5),
                        bearerHeaders(userA.accessToken())),
                String.class);
        assertThat(forbiddenResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> unauthResp = restTemplate.exchange(
                "/api/repos/" + repoA.id() + "/search",
                HttpMethod.POST,
                new HttpEntity<>(new HybridSearchRequest("JwtAuthenticationFilter", null, null, 5)),
                String.class);
        assertThat(unauthResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<String> invalidResp = restTemplate.exchange(
                "/api/repos/" + repoA.id() + "/search",
                HttpMethod.POST,
                new HttpEntity<>(new HybridSearchRequest("   ", null, null, 5),
                        bearerHeaders(userA.accessToken())),
                String.class);
        assertThat(invalidResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private void ingestAndWait(UUID repoId, String accessToken) throws InterruptedException {
        ResponseEntity<IngestionJobResponse> resp = restTemplate.exchange(
                "/api/repos/" + repoId + "/ingest",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(accessToken)),
                IngestionJobResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadlineNanos) {
            ResponseEntity<IngestionJobResponse> statusResp = restTemplate.exchange(
                    "/api/repos/" + repoId + "/status",
                    HttpMethod.GET,
                    new HttpEntity<>(bearerHeaders(accessToken)),
                    IngestionJobResponse.class);
            if (statusResp.getStatusCode() == HttpStatus.OK && statusResp.getBody() != null) {
                IngestionJobStatus status = statusResp.getBody().status();
                if (status == IngestionJobStatus.COMPLETED) {
                    return;
                }
                if (status == IngestionJobStatus.FAILED) {
                    throw new AssertionError("Ingestion failed: " + statusResp.getBody().errorMessage());
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for ingestion job");
    }

    private AuthResponse registerUser(String email, String fullName) {
        AuthResponse response = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest(email, "StrongPass123", fullName),
                AuthResponse.class).getBody();
        assertThat(response).isNotNull();
        return response;
    }

    private RepoResponse registerRepo(String accessToken, String githubUrl) {
        ResponseEntity<RepoResponse> resp = restTemplate.exchange(
                "/api/repos",
                HttpMethod.POST,
                new HttpEntity<>(new CreateRepoRequest(githubUrl, null, "main", null), bearerHeaders(accessToken)),
                RepoResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(resp.getBody()).isNotNull();
        return resp.getBody();
    }

    private HttpHeaders bearerHeaders(String accessToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        return headers;
    }
}
