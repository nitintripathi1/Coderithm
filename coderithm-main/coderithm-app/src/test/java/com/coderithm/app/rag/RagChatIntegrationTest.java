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
import com.coderithm.app.rag.api.dto.ConversationDetailResponse;
import com.coderithm.app.rag.api.dto.ConversationSummaryResponse;
import com.coderithm.app.rag.api.dto.RagChatRequest;
import com.coderithm.app.rag.api.dto.RagChatResponse;
import com.coderithm.app.rag.repository.ChatConversationRepository;
import com.coderithm.app.rag.repository.ChatMessageRepository;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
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

@Import(IngestionIntegrationTest.LocalGitResolverConfig.class)
@TestPropertySource(properties = {
        "coderithm.ingestion.workspace-dir=${java.io.tmpdir}/coderithm-rag-ws-${random.uuid}"
})
class RagChatIntegrationTest extends AbstractIntegrationTest {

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
    void answersAuthDependencyConfigEntityAndUnknownQuestionsWithCitationsAndHistory() throws Exception {
        Path repoDir = tempDir.resolve("rag-sample-repo");
        Files.createDirectories(repoDir.resolve("src/main/java/com/sample/auth"));
        Files.createDirectories(repoDir.resolve("src/main/java/com/sample/repo"));
        Files.createDirectories(repoDir.resolve("src/main/java/com/sample/entity"));
        Files.createDirectories(repoDir.resolve("src/main/resources"));

        try (Git git = Git.init().setDirectory(repoDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repoDir.resolve("src/main/java/com/sample/auth/JwtAuthenticationFilter.java"), """
                    package com.sample.auth;
                    public class JwtAuthenticationFilter {
                        private final JwtTokenProvider jwtTokenProvider;
                        public JwtAuthenticationFilter(JwtTokenProvider jwtTokenProvider) {
                            this.jwtTokenProvider = jwtTokenProvider;
                        }
                        public String authenticateRequest(String bearerHeader) {
                            return jwtTokenProvider.parseSubject(bearerHeader);
                        }
                    }
                    """);
            Files.writeString(repoDir.resolve("src/main/java/com/sample/repo/WorkspaceAccessService.java"), """
                    package com.sample.repo;
                    public class WorkspaceAccessService {
                        private final RepoMetadataRepository metadataRepository;
                        private final SecurityAuditClient securityAuditClient;
                        public WorkspaceAccessService(RepoMetadataRepository metadataRepository,
                                                      SecurityAuditClient securityAuditClient) {
                            this.metadataRepository = metadataRepository;
                            this.securityAuditClient = securityAuditClient;
                        }
                        public void assertOwnership(String repoId, String ownerId) {
                            securityAuditClient.logCheck(repoId, ownerId);
                            metadataRepository.findByIdAndOwnerId(repoId, ownerId);
                        }
                    }
                    """);
            Files.writeString(repoDir.resolve("src/main/java/com/sample/entity/IngestionAuditEntity.java"), """
                    package com.sample.entity;
                    import jakarta.persistence.Column;
                    import jakarta.persistence.Entity;
                    import jakarta.persistence.Table;
                    @Entity
                    @Table(name = "ingestion_audits")
                    public class IngestionAuditEntity {
                        @Column(name = "commit_sha", nullable = false)
                        private String commitSha;
                        @Column(name = "indexed_chunks", nullable = false)
                        private int indexedChunks;
                    }
                    """);
            Files.writeString(repoDir.resolve("src/main/resources/application.yml"), """
                    spring:
                      datasource:
                        hikari:
                          maximum-pool-size: 25
                    coderithm:
                      rag:
                        retrieval:
                          final-top-k: 5
                    """);

            git.add().addFilepattern(".").call();
            git.commit().setMessage("Sample codebase for RAG verification").setAuthor("Dev", "dev@coderithm.io").call();
        }

        AuthResponse owner = registerUser("rag-owner@coderithm.io", "RAG Owner");
        AuthResponse intruder = registerUser("rag-intruder@coderithm.io", "Intruder");

        String url = "https://github.com/acme/rag-sample";
        targetResolver.register(url, repoDir.toUri().toString());
        RepoResponse repo = registerRepo(owner.accessToken(), url);
        ingestAndWait(repo.id(), owner.accessToken());

        // 1. Authentication question
        RagChatResponse authResp = postChat(repo.id(), owner.accessToken(),
                new RagChatRequest("How does JwtAuthenticationFilter authenticate incoming requests?", null, null, null));
        assertThat(authResp.sufficientContext()).isTrue();
        assertThat(authResp.answer()).contains("JwtAuthenticationFilter");
        assertThat(authResp.citations()).isNotEmpty();
        assertThat(authResp.citations().getFirst().filePath())
                .isEqualTo("src/main/java/com/sample/auth/JwtAuthenticationFilter.java");
        assertThat(authResp.citations().getFirst().startLine()).isGreaterThanOrEqualTo(1);
        assertThat(authResp.citations().getFirst().endLine())
                .isGreaterThanOrEqualTo(authResp.citations().getFirst().startLine());

        // 2. Service dependencies question
        RagChatResponse depResp = postChat(repo.id(), owner.accessToken(),
                new RagChatRequest("What dependencies does WorkspaceAccessService inject?", null, null, null));
        assertThat(depResp.sufficientContext()).isTrue();
        assertThat(depResp.answer()).contains("RepoMetadataRepository").contains("SecurityAuditClient");
        assertThat(depResp.citations()).anyMatch(c ->
                c.filePath().equals("src/main/java/com/sample/repo/WorkspaceAccessService.java"));

        // 3. Configuration question
        RagChatResponse cfgResp = postChat(repo.id(), owner.accessToken(),
                new RagChatRequest("What maximum-pool-size is set in src/main/resources/application.yml?",
                        null, "yaml", "src/main/resources/"));
        assertThat(cfgResp.sufficientContext()).isTrue();
        assertThat(cfgResp.answer()).contains("maximum-pool-size: 25");
        assertThat(cfgResp.citations()).anyMatch(c -> c.filePath().equals("src/main/resources/application.yml"));

        // 4. Database entity + multi-turn conversation history
        RagChatResponse entityTurn1 = postChat(repo.id(), owner.accessToken(),
                new RagChatRequest("What table does IngestionAuditEntity map to?", null, null, null));
        assertThat(entityTurn1.sufficientContext()).isTrue();
        assertThat(entityTurn1.answer()).contains("ingestion_audits");
        UUID conversationId = entityTurn1.conversationId();

        RagChatResponse entityTurn2 = postChat(repo.id(), owner.accessToken(),
                new RagChatRequest("What columns does that entity define?", conversationId, null, null));
        assertThat(entityTurn2.conversationId()).isEqualTo(conversationId);
        assertThat(entityTurn2.sufficientContext()).isTrue();
        assertThat(entityTurn2.answer()).contains("commit_sha").contains("indexed_chunks");

        // Verify conversation history messages were forwarded to ChatModel on turn 2
        List<Prompt> prompts = chatModel.recordedPrompts();
        Prompt lastPrompt = prompts.getLast();
        assertThat(lastPrompt.getInstructions())
                .anySatisfy(m -> {
                    assertThat(m.getMessageType()).isEqualTo(MessageType.USER);
                    assertThat(m.getText()).isEqualTo("What table does IngestionAuditEntity map to?");
                })
                .anySatisfy(m -> assertThat(m.getMessageType()).isEqualTo(MessageType.ASSISTANT));

        // Verify conversation list and detail endpoints return persisted history + citations
        ResponseEntity<List<ConversationSummaryResponse>> convListResp = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/conversations",
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(owner.accessToken())),
                new ParameterizedTypeReference<>() {
                });
        assertThat(convListResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(convListResp.getBody()).hasSize(4);

        ResponseEntity<ConversationDetailResponse> convDetailResp = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/conversations/" + conversationId,
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(owner.accessToken())),
                ConversationDetailResponse.class);
        assertThat(convDetailResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(convDetailResp.getBody()).isNotNull();
        assertThat(convDetailResp.getBody().messages()).hasSize(4);
        assertThat(convDetailResp.getBody().messages().get(1).citations()).isNotEmpty();

        // 5. Unknown information explicitly reports missing context with zero citations
        RagChatResponse unknownResp = postChat(repo.id(), owner.accessToken(),
                new RagChatRequest("How are Stripe billing webhooks verified with Kubernetes Helm?", null, null, null));
        assertThat(unknownResp.sufficientContext()).isFalse();
        assertThat(unknownResp.citations()).isEmpty();
        assertThat(unknownResp.answer().toLowerCase()).contains("does not contain");

        // 6. Hallucinated chunk IDs emitted by LLM are discarded while real cited chunk IDs resolve
        UUID fabricatedId = UUID.randomUUID();
        chatModel.setScriptedResponder(prompt -> """
                {"answer":"Grounded answer with filtered citations","sufficientContext":true,"citedChunkIds":["%s"]}
                """.formatted(fabricatedId));
        RagChatResponse hallucinatedIdResp = postChat(repo.id(), owner.accessToken(),
                new RagChatRequest("Explain JwtAuthenticationFilter", null, null, null));
        assertThat(hallucinatedIdResp.sufficientContext()).isTrue();
        assertThat(hallucinatedIdResp.citations()).isEmpty();

        // 7. Security, ownership, validation, not-found conversation, and Groq provider errors
        ResponseEntity<String> forbiddenChat = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/chat",
                HttpMethod.POST,
                new HttpEntity<>(new RagChatRequest("Explain auth", null, null, null),
                        bearerHeaders(intruder.accessToken())),
                String.class);
        assertThat(forbiddenChat.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> forbiddenHistory = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/conversations/" + conversationId,
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(intruder.accessToken())),
                String.class);
        assertThat(forbiddenHistory.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> missingConv = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/conversations/" + UUID.randomUUID(),
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(owner.accessToken())),
                String.class);
        assertThat(missingConv.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        ResponseEntity<String> unauthChat = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/chat",
                HttpMethod.POST,
                new HttpEntity<>(new RagChatRequest("Explain auth", null, null, null)),
                String.class);
        assertThat(unauthChat.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<String> blankQuestion = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/chat",
                HttpMethod.POST,
                new HttpEntity<>(new RagChatRequest("   ", null, null, null), bearerHeaders(owner.accessToken())),
                String.class);
        assertThat(blankQuestion.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        chatModel.failNextCallWith(new NonTransientAiException("Simulated Groq failure"));
        ResponseEntity<String> providerFailure = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/chat",
                HttpMethod.POST,
                new HttpEntity<>(new RagChatRequest("Describe WorkspaceAccessService failure path", null, null, null),
                        bearerHeaders(owner.accessToken())),
                String.class);
        assertThat(providerFailure.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
    }

    private RagChatResponse postChat(UUID repoId, String accessToken, RagChatRequest request) {
        ResponseEntity<RagChatResponse> resp = restTemplate.exchange(
                "/api/repos/" + repoId + "/chat",
                HttpMethod.POST,
                new HttpEntity<>(request, bearerHeaders(accessToken)),
                RagChatResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody()).isNotNull();
        return resp.getBody();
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
