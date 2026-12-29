package com.coderithm.app.rag;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.embedding.DeterministicTestEmbeddingModel;
import com.coderithm.app.ingestion.repository.CodeChunkRepository;
import com.coderithm.app.ingestion.repository.IndexedFileRepository;
import com.coderithm.app.ingestion.repository.IngestionJobRepository;
import com.coderithm.app.rag.api.dto.ChatRequest;
import com.coderithm.app.rag.repository.ChatConversationRepository;
import com.coderithm.app.rag.repository.ChatMessageRepository;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = {
        "coderithm.rag.rate-limit.enabled=true",
        "coderithm.rag.rate-limit.capacity=3",
        "coderithm.rag.rate-limit.refill-tokens=3",
        "coderithm.rag.rate-limit.refill-period-seconds=60"
})
class RateLimitingIntegrationTest extends AbstractIntegrationTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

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
    void enforcesPerUserBucket4jRateLimitInRedisAndIsolatesAcrossUsers() throws Exception {
        AuthResponse userA = registerUser("rl-a@coderithm.io", "Rate User A");
        AuthResponse userB = registerUser("rl-b@coderithm.io", "Rate User B");

        RepoResponse repoA = registerRepo(userA.accessToken(), "https://github.com/acme/rl-a");
        RepoResponse repoB = registerRepo(userB.accessToken(), "https://github.com/acme/rl-b");

        for (int i = 1; i <= 3; i++) {
            HttpResponse<String> ok = postChatRaw(userA.accessToken(),
                    new ChatRequest(repoA.id(), "Question " + i, null, null, null));
            assertThat(ok.statusCode()).isEqualTo(200);
        }

        HttpResponse<String> rejected = postChatRaw(userA.accessToken(),
                new ChatRequest(repoA.id(), "Question 4 exceeds limit", null, null, null));
        assertThat(rejected.statusCode()).isEqualTo(429);
        assertThat(rejected.headers().firstValue("Retry-After")).isPresent();
        assertThat(rejected.body()).contains("Rate limit exceeded");

        // Verify Bucket4j state key exists in Redis for User A
        assertThat(stringRedisTemplate.keys("coderithm:ratelimit:chat:*")).isNotEmpty();

        // Separate user still has full bucket capacity
        HttpResponse<String> userBOk = postChatRaw(userB.accessToken(),
                new ChatRequest(repoB.id(), "User B request", null, null, null));
        assertThat(userBOk.statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> postChatRaw(String accessToken, ChatRequest request) throws Exception {
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/api/chat"))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + accessToken)
                .header("Content-Type", "application/json")
                .header("Accept", "text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(request)))
                .build();
        return httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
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
