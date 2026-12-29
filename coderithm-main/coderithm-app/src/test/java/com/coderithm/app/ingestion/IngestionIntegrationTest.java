package com.coderithm.app.ingestion;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.common.exception.ApiErrorResponse;
import com.coderithm.app.ingestion.api.dto.IngestionJobResponse;
import com.coderithm.app.ingestion.config.IngestionProperties;
import com.coderithm.app.ingestion.domain.CodeChunk;
import com.coderithm.app.ingestion.domain.IngestionJobStatus;
import com.coderithm.app.ingestion.repository.CodeChunkRepository;
import com.coderithm.app.ingestion.repository.IndexedFileRepository;
import com.coderithm.app.ingestion.repository.IngestionJobRepository;
import com.coderithm.app.ingestion.service.GitCloneTargetResolver;
import com.coderithm.app.ingestion.service.GitUrlValidator;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Import(IngestionIntegrationTest.LocalGitResolverConfig.class)
@TestPropertySource(properties = {
        "coderithm.ingestion.workspace-dir=${java.io.tmpdir}/coderithm-it-ws-${random.uuid}"
})
public class IngestionIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    Path tempDir;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private LocalGitResolverConfig.RoutingTargetResolver targetResolver;

    @Autowired
    private IngestionProperties ingestionProperties;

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
        codeChunkRepository.deleteAll();
        indexedFileRepository.deleteAll();
        jobRepository.deleteAll();
        repoJpaRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void ingestClonesRepoFiltersBinariesDetectsSecretsChunksAndCleansWorkspace() throws Exception {
        Path origin = tempDir.resolve("origin-full");
        String fakeSecret = "gsk_1234567890abcdefghijklmnop";

        try (Git git = Git.init().setDirectory(origin.toFile()).setInitialBranch("main").call()) {
            Files.createDirectories(origin.resolve("src/main/java"));
            Files.createDirectories(origin.resolve("config"));
            Files.createDirectories(origin.resolve("assets"));
            Files.createDirectories(origin.resolve("node_modules/pkg"));

            Files.writeString(origin.resolve("src/main/java/Greeter.java"), """
                    package com.acme;

                    public class Greeter {
                        public String greet() {
                            return "hello";
                        }
                    }
                    """);
            Files.writeString(origin.resolve("README.md"), "# Acme\nDocumentation text.\n");
            Files.writeString(origin.resolve("config/secrets.yml"), "groqKey: \"" + fakeSecret + "\"\n");
            Files.write(origin.resolve("assets/logo.png"), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x00});
            Files.writeString(origin.resolve("node_modules/pkg/index.js"), "console.log('ignored');");

            git.add().addFilepattern(".").call();
            git.commit().setMessage("Initial commit").setAuthor("Dev", "dev@coderithm.io").call();
        }

        String githubUrl = "https://github.com/acme/full-demo";
        targetResolver.register(githubUrl, origin.toUri().toString());

        AuthResponse owner = registerUser("ingest-owner@coderithm.io", "Owner");
        RepoResponse repo = registerRepo(owner.accessToken(), githubUrl, "main");

        ResponseEntity<IngestionJobResponse> startResp = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/ingest",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(owner.accessToken())),
                IngestionJobResponse.class);

        assertThat(startResp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(startResp.getBody()).isNotNull();
        assertThat(startResp.getBody().status()).isEqualTo(IngestionJobStatus.QUEUED);

        IngestionJobResponse completed = awaitTerminalStatus(repo.id(), owner.accessToken());
        assertThat(completed.status()).isEqualTo(IngestionJobStatus.COMPLETED);
        assertThat(completed.commitSha()).matches("^[0-9a-f]{40}$");
        assertThat(completed.filesProcessed()).isEqualTo(2);
        assertThat(completed.filesSkipped()).isEqualTo(2);
        assertThat(completed.chunksCreated()).isGreaterThanOrEqualTo(2);
        assertThat(completed.skippedFiles())
                .extracting("filePath", "reason", "category")
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("assets/logo.png", "BINARY_OR_ASSET_FILE", "png"),
                        org.assertj.core.groups.Tuple.tuple("config/secrets.yml", "SECRET_DETECTED", "GROQ_API_KEY"));

        List<CodeChunk> chunks = codeChunkRepository.findAllByRepoIdOrderByFilePathAscStartLineAsc(repo.id());
        assertThat(chunks).isNotEmpty();
        assertThat(chunks).noneSatisfy(chunk -> assertThat(chunk.getContent()).contains(fakeSecret));
        assertThat(chunks).extracting(CodeChunk::getFilePath)
                .contains("README.md", "src/main/java/Greeter.java")
                .doesNotContain("config/secrets.yml", "assets/logo.png", "node_modules/pkg/index.js");

        assertWorkspaceIsClean();
    }

    @Test
    void incrementalIndexingPreservesUnchangedChunksUpdatesModifiedAndDeletesRemoved() throws Exception {
        Path origin = tempDir.resolve("origin-incremental");
        try (Git git = Git.init().setDirectory(origin.toFile()).setInitialBranch("main").call()) {
            Files.writeString(origin.resolve("Unchanged.java"), "public class Unchanged {}\n");
            Files.writeString(origin.resolve("Modified.java"), "public class Modified { int v = 1; }\n");
            Files.writeString(origin.resolve("Removed.java"), "public class Removed {}\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Commit 1").setAuthor("Dev", "dev@coderithm.io").call();
        }

        String githubUrl = "https://github.com/acme/incremental-demo";
        targetResolver.register(githubUrl, origin.toUri().toString());

        AuthResponse owner = registerUser("inc@coderithm.io", "Inc User");
        RepoResponse repo = registerRepo(owner.accessToken(), githubUrl, "main");

        restTemplate.exchange(
                "/api/repos/" + repo.id() + "/ingest",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(owner.accessToken())),
                IngestionJobResponse.class);
        IngestionJobResponse first = awaitTerminalStatus(repo.id(), owner.accessToken());
        assertThat(first.status()).isEqualTo(IngestionJobStatus.COMPLETED);

        List<UUID> unchangedChunkIdsBefore = codeChunkRepository
                .findAllByRepoIdAndFilePathOrderByStartLineAsc(repo.id(), "Unchanged.java")
                .stream()
                .map(CodeChunk::getId)
                .toList();
        assertThat(unchangedChunkIdsBefore).hasSize(1);

        // Update repository on disk
        String secondCommitSha;
        try (Git git = Git.open(origin.toFile())) {
            Files.writeString(origin.resolve("Modified.java"), "public class Modified { int v = 2; }\n");
            Files.writeString(origin.resolve("Added.java"), "public class Added {}\n");
            Files.delete(origin.resolve("Removed.java"));
            git.rm().addFilepattern("Removed.java").call();
            git.add().addFilepattern(".").call();
            RevCommit c2 = git.commit().setMessage("Commit 2").setAuthor("Dev", "dev@coderithm.io").call();
            secondCommitSha = c2.getId().getName();
        }

        restTemplate.exchange(
                "/api/repos/" + repo.id() + "/ingest",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(owner.accessToken())),
                IngestionJobResponse.class);
        IngestionJobResponse second = awaitTerminalStatus(repo.id(), owner.accessToken());
        assertThat(second.status()).isEqualTo(IngestionJobStatus.COMPLETED);
        assertThat(second.commitSha()).isEqualTo(secondCommitSha);
        // Only Modified.java and Added.java created new chunks; Unchanged.java was reused
        assertThat(second.chunksCreated()).isEqualTo(2);

        List<UUID> unchangedChunkIdsAfter = codeChunkRepository
                .findAllByRepoIdAndFilePathOrderByStartLineAsc(repo.id(), "Unchanged.java")
                .stream()
                .map(CodeChunk::getId)
                .toList();
        assertThat(unchangedChunkIdsAfter).containsExactlyElementsOf(unchangedChunkIdsBefore);

        assertThat(codeChunkRepository.findAllByRepoIdAndFilePathOrderByStartLineAsc(repo.id(), "Removed.java"))
                .isEmpty();
        assertThat(codeChunkRepository.findAllByRepoIdAndFilePathOrderByStartLineAsc(repo.id(), "Modified.java"))
                .singleElement()
                .satisfies(chunk -> assertThat(chunk.getContent()).contains("int v = 2;"));
        assertThat(codeChunkRepository.findAllByRepoIdAndFilePathOrderByStartLineAsc(repo.id(), "Added.java"))
                .hasSize(1);

        // Now trigger full reindex -> recreates chunks for Unchanged.java with latest commit SHA
        ResponseEntity<IngestionJobResponse> reindexResp = restTemplate.exchange(
                "/api/repos/" + repo.id() + "/reindex",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(owner.accessToken())),
                IngestionJobResponse.class);
        assertThat(reindexResp.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

        IngestionJobResponse reindexed = awaitTerminalStatus(repo.id(), owner.accessToken());
        assertThat(reindexed.status()).isEqualTo(IngestionJobStatus.COMPLETED);
        assertThat(reindexed.reindex()).isTrue();
        assertThat(reindexed.chunksCreated()).isEqualTo(3);

        List<UUID> unchangedChunkIdsReindexed = codeChunkRepository
                .findAllByRepoIdAndFilePathOrderByStartLineAsc(repo.id(), "Unchanged.java")
                .stream()
                .map(CodeChunk::getId)
                .toList();
        assertThat(unchangedChunkIdsReindexed).hasSize(1);
        assertThat(unchangedChunkIdsReindexed).isNotEqualTo(unchangedChunkIdsBefore);
    }

    @Test
    void failedIngestionPreservesExistingChunksAndCleansWorkspace() throws Exception {
        Path origin = tempDir.resolve("origin-fail");
        try (Git git = Git.init().setDirectory(origin.toFile()).setInitialBranch("main").call()) {
            Files.writeString(origin.resolve("App.java"), "public class App {}\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Commit 1").setAuthor("Dev", "dev@coderithm.io").call();
        }

        String githubUrl = "https://github.com/acme/fail-demo";
        targetResolver.register(githubUrl, origin.toUri().toString());

        AuthResponse owner = registerUser("fail@coderithm.io", "Fail User");
        RepoResponse repo = registerRepo(owner.accessToken(), githubUrl, "main");

        restTemplate.exchange(
                "/api/repos/" + repo.id() + "/ingest",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(owner.accessToken())),
                IngestionJobResponse.class);
        IngestionJobResponse first = awaitTerminalStatus(repo.id(), owner.accessToken());
        assertThat(first.status()).isEqualTo(IngestionJobStatus.COMPLETED);
        long initialChunkCount = codeChunkRepository.countByRepoId(repo.id());
        assertThat(initialChunkCount).isEqualTo(1);

        // Point to an inaccessible local repository path for the next ingestion attempt
        Path missingOrigin = tempDir.resolve("deleted-origin");
        targetResolver.register(githubUrl, missingOrigin.toUri().toString());

        restTemplate.exchange(
                "/api/repos/" + repo.id() + "/ingest",
                HttpMethod.POST,
                new HttpEntity<>(bearerHeaders(owner.accessToken())),
                IngestionJobResponse.class);
        IngestionJobResponse failed = awaitTerminalStatus(repo.id(), owner.accessToken());
        assertThat(failed.status()).isEqualTo(IngestionJobStatus.FAILED);
        assertThat(failed.errorMessage()).isNotBlank();
        assertThat(failed.errorMessage()).doesNotContain(tempDir.toString());

        // Existing indexed chunks remain completely intact
        assertThat(codeChunkRepository.countByRepoId(repo.id())).isEqualTo(initialChunkCount);
        assertWorkspaceIsClean();
    }

    @Test
    void preventsDuplicateActiveIngestionJobs() throws Exception {
        Path origin = tempDir.resolve("origin-dup");
        try (Git git = Git.init().setDirectory(origin.toFile()).setInitialBranch("main").call()) {
            Files.writeString(origin.resolve("App.java"), "public class App {}\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Commit 1").setAuthor("Dev", "dev@coderithm.io").call();
        }

        String githubUrl = "https://github.com/acme/dup-demo";
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        targetResolver.registerBlocked(githubUrl, origin.toUri().toString(), entered, release);

        AuthResponse owner = registerUser("dup-ingest@coderithm.io", "Dup User");
        RepoResponse repo = registerRepo(owner.accessToken(), githubUrl, "main");

        try {
            ResponseEntity<IngestionJobResponse> first = restTemplate.exchange(
                    "/api/repos/" + repo.id() + "/ingest",
                    HttpMethod.POST,
                    new HttpEntity<>(bearerHeaders(owner.accessToken())),
                    IngestionJobResponse.class);
            assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();

            ResponseEntity<ApiErrorResponse> duplicate = restTemplate.exchange(
                    "/api/repos/" + repo.id() + "/ingest",
                    HttpMethod.POST,
                    new HttpEntity<>(bearerHeaders(owner.accessToken())),
                    ApiErrorResponse.class);
            assertThat(duplicate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        } finally {
            release.countDown();
        }

        IngestionJobResponse done = awaitTerminalStatus(repo.id(), owner.accessToken());
        assertThat(done.status()).isEqualTo(IngestionJobStatus.COMPLETED);
    }

    @Test
    void enforcesOwnershipAndRejectsUnauthorizedRequests() {
        AuthResponse owner = registerUser("own1@coderithm.io", "Owner One");
        AuthResponse other = registerUser("own2@coderithm.io", "Other User");
        RepoResponse repo = registerRepo(owner.accessToken(), "https://github.com/acme/auth-check", "main");

        // Unauthenticated -> 401
        assertThat(restTemplate.postForEntity("/api/repos/" + repo.id() + "/ingest", null, ApiErrorResponse.class)
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(restTemplate.getForEntity("/api/repos/" + repo.id() + "/status", ApiErrorResponse.class)
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(restTemplate.postForEntity("/api/repos/" + repo.id() + "/reindex", null, ApiErrorResponse.class)
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Non-owner -> 403
        HttpHeaders otherHeaders = bearerHeaders(other.accessToken());
        assertThat(restTemplate.exchange(
                "/api/repos/" + repo.id() + "/ingest", HttpMethod.POST, new HttpEntity<>(otherHeaders),
                ApiErrorResponse.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(restTemplate.exchange(
                "/api/repos/" + repo.id() + "/status", HttpMethod.GET, new HttpEntity<>(otherHeaders),
                ApiErrorResponse.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(restTemplate.exchange(
                "/api/repos/" + repo.id() + "/reindex", HttpMethod.POST, new HttpEntity<>(otherHeaders),
                ApiErrorResponse.class).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private IngestionJobResponse awaitTerminalStatus(UUID repoId, String accessToken) throws InterruptedException {
        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadlineNanos) {
            ResponseEntity<IngestionJobResponse> resp = restTemplate.exchange(
                    "/api/repos/" + repoId + "/status",
                    HttpMethod.GET,
                    new HttpEntity<>(bearerHeaders(accessToken)),
                    IngestionJobResponse.class);
            if (resp.getStatusCode() == HttpStatus.OK && resp.getBody() != null) {
                IngestionJobStatus status = resp.getBody().status();
                if (status == IngestionJobStatus.COMPLETED || status == IngestionJobStatus.FAILED) {
                    return resp.getBody();
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for ingestion job to finish");
    }

    private void assertWorkspaceIsClean() throws Exception {
        Path ws = Path.of(ingestionProperties.workspaceDir());
        if (Files.exists(ws)) {
            try (var stream = Files.list(ws)) {
                assertThat(stream.count()).isZero();
            }
        }
    }

    private AuthResponse registerUser(String email, String fullName) {
        AuthResponse response = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest(email, "StrongPass123", fullName),
                AuthResponse.class).getBody();
        assertThat(response).isNotNull();
        return response;
    }

    private RepoResponse registerRepo(String accessToken, String githubUrl, String branch) {
        ResponseEntity<RepoResponse> resp = restTemplate.exchange(
                "/api/repos",
                HttpMethod.POST,
                new HttpEntity<>(new CreateRepoRequest(githubUrl, null, branch, null), bearerHeaders(accessToken)),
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

    @TestConfiguration
    public static class LocalGitResolverConfig {

        @Bean
        @Primary
        public RoutingTargetResolver routingTargetResolver(GitUrlValidator validator) {
            return new RoutingTargetResolver(validator);
        }

        public static class RoutingTargetResolver implements GitCloneTargetResolver {

            private final GitUrlValidator validator;
            private final Map<String, String> targetMap = new ConcurrentHashMap<>();
            private final Map<String, BlockingGate> gateMap = new ConcurrentHashMap<>();

            public RoutingTargetResolver(GitUrlValidator validator) {
                this.validator = validator;
            }

            public void register(String githubUrl, String localUri) {
                targetMap.put(githubUrl, localUri);
                gateMap.remove(githubUrl);
            }

            public void registerBlocked(String githubUrl,
                                        String localUri,
                                        CountDownLatch entered,
                                        CountDownLatch release) {
                targetMap.put(githubUrl, localUri);
                gateMap.put(githubUrl, new BlockingGate(entered, release));
            }

            public void clear() {
                targetMap.clear();
                gateMap.clear();
            }

            @Override
            public String resolveCloneUri(String registeredGithubUrl) {
                String validated = validator.validatePublicGithubUrl(registeredGithubUrl);
                BlockingGate gate = gateMap.get(validated);
                if (gate != null) {
                    gate.entered().countDown();
                    try {
                        gate.release().await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                }
                return targetMap.getOrDefault(validated, validated);
            }

            private record BlockingGate(CountDownLatch entered, CountDownLatch release) {
            }
        }
    }
}
