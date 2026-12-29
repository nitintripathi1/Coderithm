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
import com.coderithm.app.rag.api.dto.ChatRequest;
import com.coderithm.app.rag.api.dto.ConversationDetailResponse;
import com.coderithm.app.rag.repository.ChatConversationRepository;
import com.coderithm.app.rag.repository.ChatMessageRepository;
import com.coderithm.app.rag.service.RagCacheService;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Import(IngestionIntegrationTest.LocalGitResolverConfig.class)
@TestPropertySource(properties = {
        "coderithm.ingestion.workspace-dir=${java.io.tmpdir}/coderithm-stream-ws-${random.uuid}",
        "coderithm.rag.streaming.timeout-millis=600"
})
class StreamingAndRedisIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    Path tempDir;

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private RagCacheService ragCacheService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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

    private final HttpClient httpClient = HttpClient.newHttpClient();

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
    void streamsSseEventsCachesExactQuestionsInvalidatesOnReindexAndDeleteAndSupportsRedisMemoryIsolation()
            throws Exception {
        Path repoADir = tempDir.resolve("stream-repo-a");
        Files.createDirectories(repoADir.resolve("src/main/java/com/acme/auth"));
        Files.createDirectories(repoADir.resolve("src/main/java/com/acme/entity"));
        try (Git git = Git.init().setDirectory(repoADir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repoADir.resolve("src/main/java/com/acme/auth/TokenAuthFilter.java"), """
                    package com.acme.auth;
                    public class TokenAuthFilter {
                        public boolean validateBearerToken(String token) {
                            return token != null && token.startsWith("Bearer ");
                        }
                    }
                    """);
            Files.writeString(repoADir.resolve("src/main/java/com/acme/entity/BillingAccountEntity.java"), """
                    package com.acme.entity;
                    import jakarta.persistence.Column;
                    import jakarta.persistence.Entity;
                    import jakarta.persistence.Table;
                    @Entity
                    @Table(name = "billing_accounts")
                    public class BillingAccountEntity {
                        @Column(name = "account_tier")
                        private String accountTier;
                        @Column(name = "monthly_quota")
                        private int monthlyQuota;
                    }
                    """);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Init repo A").setAuthor("Dev", "dev@coderithm.io").call();
        }

        Path repoBDir = tempDir.resolve("stream-repo-b");
        Files.createDirectories(repoBDir.resolve("src/main/java/com/beta"));
        try (Git git = Git.init().setDirectory(repoBDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repoBDir.resolve("src/main/java/com/beta/InventoryLedgerService.java"), """
                    package com.beta;
                    public class InventoryLedgerService {
                        public int reserveStockUnits(String sku, int qty) {
                            return qty;
                        }
                    }
                    """);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Init repo B").setAuthor("DevB", "devb@coderithm.io").call();
        }

        AuthResponse userA = registerUser("stream-a@coderithm.io", "Stream User A");
        AuthResponse userB = registerUser("stream-b@coderithm.io", "Stream User B");

        String urlA = "https://github.com/acme/stream-repo-a";
        String urlB = "https://github.com/acme/stream-repo-b";
        targetResolver.register(urlA, repoADir.toUri().toString());
        targetResolver.register(urlB, repoBDir.toUri().toString());

        RepoResponse repoA = registerRepo(userA.accessToken(), urlA);
        RepoResponse repoB = registerRepo(userB.accessToken(), urlB);

        ingestAndWait(repoA.id(), userA.accessToken(), false);
        ingestAndWait(repoB.id(), userB.accessToken(), false);

        // Verify PostgreSQL uses standard conversations & messages tables
        Integer convTableExists = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='public' AND table_name IN ('conversations','messages')",
                Integer.class);
        assertThat(convTableExists).isEqualTo(2);

        // 1. SSE Streaming + Cache MISS on first request
        String question = "How does TokenAuthFilter validateBearerToken work?";
        SseStreamResult missResult = postSseChat(userA.accessToken(), new ChatRequest(repoA.id(), question, null, null, null));
        assertThat(missResult.statusCode()).isEqualTo(200);
        assertThat(missResult.contentType()).contains("text/event-stream");
        assertThat(missResult.tokens().size()).isGreaterThan(1);
        assertThat(missResult.assembledAnswer()).contains("TokenAuthFilter");
        assertThat(missResult.assembledAnswer()).doesNotContain("CODERITHM_CITATIONS");
        assertThat(missResult.eventOrder()).startsWith("token").endsWith("citations", "done");
        assertThat(missResult.citations().path("citations")).isNotEmpty();
        assertThat(missResult.citations().path("citations").get(0).path("filePath").asText())
                .isEqualTo("src/main/java/com/acme/auth/TokenAuthFilter.java");
        assertThat(missResult.done().path("cached").asBoolean()).isFalse();
        assertThat(chatModel.recordedPrompts()).hasSize(1);

        // Verify Redis cache entry exists with configured TTL
        String cacheKey = "coderithm:rag:qcache:entry:" + repoA.id() + ":"
                + ragCacheService.computeExactCacheHash(repoA.id(), question);
        assertThat(stringRedisTemplate.hasKey(cacheKey)).isTrue();
        Long cacheTtl = stringRedisTemplate.getExpire(cacheKey, TimeUnit.SECONDS);
        assertThat(cacheTtl).isNotNull().isPositive().isLessThanOrEqualTo(300L);

        // 2. Cache HIT with normalized whitespace/casing -> 0 additional ChatModel calls, cached=true in SSE done
        SseStreamResult hitResult = postSseChat(userA.accessToken(),
                new ChatRequest(repoA.id(), "  how does   TokenAuthFilter validateBearerToken WORK?  ", null, null, null));
        assertThat(hitResult.statusCode()).isEqualTo(200);
        assertThat(hitResult.tokens()).isNotEmpty();
        assertThat(hitResult.assembledAnswer()).isEqualTo(missResult.assembledAnswer());
        assertThat(hitResult.done().path("cached").asBoolean()).isTrue();
        assertThat(hitResult.citations().path("citations")).isNotEmpty();
        assertThat(chatModel.recordedPrompts()).hasSize(1);

        // 3. Re-indexing invalidates repository-related cache entries -> next call is a cache MISS
        ingestAndWait(repoA.id(), userA.accessToken(), true);
        assertThat(stringRedisTemplate.hasKey(cacheKey)).isFalse();

        SseStreamResult postReindexResult = postSseChat(userA.accessToken(),
                new ChatRequest(repoA.id(), question, null, null, null));
        assertThat(postReindexResult.done().path("cached").asBoolean()).isFalse();
        assertThat(chatModel.recordedPrompts()).hasSize(2);

        // 4. Multi-turn Conversation Management: PostgreSQL persistence + Redis short-term memory + fallback on TTL eviction
        SseStreamResult turn1 = postSseChat(userA.accessToken(),
                new ChatRequest(repoA.id(), "What table does BillingAccountEntity map to?", null, null, null));
        UUID conversationId = UUID.fromString(turn1.done().path("conversationId").asText());
        String memoryKey = "coderithm:rag:memory:" + userA.user().id() + ":" + repoA.id() + ":" + conversationId;
        assertThat(stringRedisTemplate.hasKey(memoryKey)).isTrue();

        SseStreamResult turn2 = postSseChat(userA.accessToken(),
                new ChatRequest(repoA.id(), "What columns does that entity define?", conversationId, null, null));
        assertThat(turn2.assembledAnswer()).contains("account_tier").contains("monthly_quota");

        // Evict Redis memory key to simulate TTL expiry -> Turn 3 falls back to PostgreSQL messages & re-warms Redis
        stringRedisTemplate.delete(memoryKey);
        assertThat(stringRedisTemplate.hasKey(memoryKey)).isFalse();

        SseStreamResult turn3 = postSseChat(userA.accessToken(),
                new ChatRequest(repoA.id(), "Which tier field was declared in it?", conversationId, null, null));
        assertThat(turn3.statusCode()).isEqualTo(200);
        assertThat(stringRedisTemplate.hasKey(memoryKey)).isTrue();
        assertThat(chatModel.recordedPrompts().getLast().getInstructions())
                .anySatisfy(msg -> assertThat(msg.getMessageType()).isEqualTo(MessageType.USER));

        ResponseEntity<ConversationDetailResponse> convDetail = restTemplate.exchange(
                "/api/repos/" + repoA.id() + "/conversations/" + conversationId,
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(userA.accessToken())),
                ConversationDetailResponse.class);
        assertThat(convDetail.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(convDetail.getBody()).isNotNull();
        assertThat(convDetail.getBody().messages()).hasSize(6);

        // 5. Conversation & Repository Isolation: User B cannot use User A's repoId or conversationId
        SseStreamResult crossUserRepoAttempt = postSseChat(userB.accessToken(),
                new ChatRequest(repoA.id(), "What is BillingAccountEntity?", null, null, null));
        assertThat(crossUserRepoAttempt.statusCode()).isEqualTo(403);

        SseStreamResult crossUserConvAttempt = postSseChat(userB.accessToken(),
                new ChatRequest(repoB.id(), "What happened previously?", conversationId, null, null));
        assertThat(crossUserConvAttempt.statusCode()).isEqualTo(404);

        // 6. Concurrent Users SSE Streaming against independent repos
        int beforeConcurrentPrompts = chatModel.recordedPrompts().size();
        CountDownLatch startGate = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Callable<SseStreamResult> taskA = () -> {
                startGate.await(5, TimeUnit.SECONDS);
                return postSseChat(userA.accessToken(),
                        new ChatRequest(repoA.id(), "Explain BillingAccountEntity fields", null, null, null));
            };
            Callable<SseStreamResult> taskB = () -> {
                startGate.await(5, TimeUnit.SECONDS);
                return postSseChat(userB.accessToken(),
                        new ChatRequest(repoB.id(), "How does InventoryLedgerService reserveStockUnits work?", null, null, null));
            };
            Future<SseStreamResult> futA = pool.submit(taskA);
            Future<SseStreamResult> futB = pool.submit(taskB);
            startGate.countDown();

            SseStreamResult resA = futA.get(15, TimeUnit.SECONDS);
            SseStreamResult resB = futB.get(15, TimeUnit.SECONDS);
            assertThat(resA.statusCode()).isEqualTo(200);
            assertThat(resB.statusCode()).isEqualTo(200);
            assertThat(resA.citations().path("citations").get(0).path("filePath").asText())
                    .contains("BillingAccountEntity.java");
            assertThat(resB.citations().path("citations").get(0).path("filePath").asText())
                    .contains("InventoryLedgerService.java");
            assertThat(chatModel.recordedPrompts().size()).isEqualTo(beforeConcurrentPrompts + 2);
        }

        // 7. Provider Timeout Handling emits SSE error event and does NOT cache or persist failed turn
        String timeoutQuestion = "Explain BillingAccountEntity under timeout";
        String timeoutCacheKey = "coderithm:rag:qcache:entry:" + repoA.id() + ":"
                + ragCacheService.computeExactCacheHash(repoA.id(), timeoutQuestion);
        long messagesBeforeTimeout = chatMessageRepository.count();

        chatModel.delayNextStream(Duration.ofMillis(1200));
        SseStreamResult timeoutResult = postSseChat(userA.accessToken(),
                new ChatRequest(repoA.id(), timeoutQuestion, null, null, null));
        assertThat(timeoutResult.statusCode()).isEqualTo(200);
        assertThat(timeoutResult.eventOrder()).containsExactly("error");
        assertThat(timeoutResult.error().path("message").asText().toLowerCase()).contains("timed out");
        assertThat(stringRedisTemplate.hasKey(timeoutCacheKey)).isFalse();
        assertThat(chatMessageRepository.count()).isEqualTo(messagesBeforeTimeout);

        // 8. Repository Deletion invalidates all Redis cache and short-term memory entries for that repo
        assertThat(stringRedisTemplate.hasKey(cacheKey)).isTrue();
        assertThat(stringRedisTemplate.hasKey(memoryKey)).isTrue();
        ResponseEntity<Void> deleteResp = restTemplate.exchange(
                "/api/repos/" + repoA.id(),
                HttpMethod.DELETE,
                new HttpEntity<>(bearerHeaders(userA.accessToken())),
                Void.class);
        assertThat(deleteResp.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(stringRedisTemplate.hasKey(cacheKey)).isFalse();
        assertThat(stringRedisTemplate.hasKey(memoryKey)).isFalse();
    }

    private SseStreamResult postSseChat(String accessToken, ChatRequest request) throws Exception {
        String body = objectMapper.writeValueAsString(request);
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/chat"))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();

        HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        String contentType = response.headers().firstValue("Content-Type").orElse("");
        if (response.statusCode() != 200) {
            return new SseStreamResult(response.statusCode(), contentType, List.of(), List.of(), null, null, null, response.body());
        }
        return parseSseFrames(response.statusCode(), contentType, response.body());
    }

    private SseStreamResult parseSseFrames(int statusCode, String contentType, String rawBody) throws Exception {
        List<String> eventOrder = new ArrayList<>();
        List<String> tokens = new ArrayList<>();
        JsonNode citations = null;
        JsonNode done = null;
        JsonNode error = null;

        String currentEvent = "message";
        StringBuilder dataBuf = new StringBuilder();
        String[] lines = rawBody.split("\\r?\\n", -1);
        for (String line : lines) {
            if (line.isEmpty()) {
                if (!dataBuf.isEmpty()) {
                    JsonNode node = objectMapper.readTree(dataBuf.toString());
                    eventOrder.add(currentEvent);
                    switch (currentEvent) {
                        case "token" -> tokens.add(node.path("text").asText());
                        case "citations" -> citations = node;
                        case "done" -> done = node;
                        case "error" -> error = node;
                        default -> {
                        }
                    }
                    dataBuf.setLength(0);
                    currentEvent = "message";
                }
            } else if (line.startsWith("event:")) {
                currentEvent = line.substring("event:".length()).trim();
            } else if (line.startsWith("data:")) {
                if (!dataBuf.isEmpty()) {
                    dataBuf.append('\n');
                }
                dataBuf.append(line.substring("data:".length()).trim());
            }
        }
        return new SseStreamResult(statusCode, contentType, eventOrder, tokens, citations, done, error, rawBody);
    }

    private void ingestAndWait(UUID repoId, String accessToken, boolean reindex) throws InterruptedException {
        String path = reindex ? "/api/repos/" + repoId + "/reindex" : "/api/repos/" + repoId + "/ingest";
        ResponseEntity<IngestionJobResponse> resp = restTemplate.exchange(
                path,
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

    private record SseStreamResult(
            int statusCode,
            String contentType,
            List<String> eventOrder,
            List<String> tokens,
            JsonNode citations,
            JsonNode done,
            JsonNode error,
            String rawBody
    ) {
        String assembledAnswer() {
            return String.join("", tokens).trim();
        }
    }
}
