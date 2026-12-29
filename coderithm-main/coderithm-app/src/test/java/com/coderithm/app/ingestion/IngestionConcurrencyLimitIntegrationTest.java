package com.coderithm.app.ingestion;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.common.exception.ApiErrorResponse;
import com.coderithm.app.ingestion.api.dto.IngestionJobResponse;
import com.coderithm.app.ingestion.domain.IngestionJobStatus;
import com.coderithm.app.ingestion.repository.CodeChunkRepository;
import com.coderithm.app.ingestion.repository.IndexedFileRepository;
import com.coderithm.app.ingestion.repository.IngestionJobRepository;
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
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Import(IngestionIntegrationTest.LocalGitResolverConfig.class)
@TestPropertySource(properties = {
        "coderithm.ingestion.workspace-dir=${java.io.tmpdir}/coderithm-conc-ws-${random.uuid}",
        "coderithm.ingestion.executor-core-pool-size=1",
        "coderithm.ingestion.executor-max-pool-size=1",
        "coderithm.ingestion.executor-queue-capacity=1"
})
class IngestionConcurrencyLimitIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    Path tempDir;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private IngestionIntegrationTest.LocalGitResolverConfig.RoutingTargetResolver targetResolver;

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
    void boundedExecutorRejectsExcessConcurrentJobsCleanly() throws Exception {
        Path origin = tempDir.resolve("origin-conc");
        try (Git git = Git.init().setDirectory(origin.toFile()).setInitialBranch("main").call()) {
            Files.writeString(origin.resolve("App.java"), "public class App {}\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Init").setAuthor("Dev", "dev@coderithm.io").call();
        }

        AuthResponse user = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest("conc@coderithm.io", "StrongPass123", "Conc User"),
                AuthResponse.class).getBody();
        assertThat(user).isNotNull();

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(user.accessToken());

        RepoResponse repo1 = createRepo(headers, "https://github.com/acme/conc-one");
        RepoResponse repo2 = createRepo(headers, "https://github.com/acme/conc-two");
        RepoResponse repo3 = createRepo(headers, "https://github.com/acme/conc-three");

        CountDownLatch enteredFirst = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        targetResolver.registerBlocked(repo1.githubUrl(), origin.toUri().toString(), enteredFirst, releaseFirst);
        targetResolver.register(repo2.githubUrl(), origin.toUri().toString());
        targetResolver.register(repo3.githubUrl(), origin.toUri().toString());

        try {
            // 1st job occupies the single worker thread
            ResponseEntity<IngestionJobResponse> resp1 = restTemplate.exchange(
                    "/api/repos/" + repo1.id() + "/ingest", HttpMethod.POST, new HttpEntity<>(headers),
                    IngestionJobResponse.class);
            assertThat(resp1.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            assertThat(enteredFirst.await(10, TimeUnit.SECONDS)).isTrue();

            // 2nd job occupies the 1-slot queue
            ResponseEntity<IngestionJobResponse> resp2 = restTemplate.exchange(
                    "/api/repos/" + repo2.id() + "/ingest", HttpMethod.POST, new HttpEntity<>(headers),
                    IngestionJobResponse.class);
            assertThat(resp2.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);

            // 3rd job exceeds bounded executor capacity (1 running + 1 queued) -> 503 Service Unavailable
            ResponseEntity<ApiErrorResponse> resp3 = restTemplate.exchange(
                    "/api/repos/" + repo3.id() + "/ingest", HttpMethod.POST, new HttpEntity<>(headers),
                    ApiErrorResponse.class);
            assertThat(resp3.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);

            // Rejected repo3 must not have a stuck QUEUED job
            assertThat(jobRepository.findTopByRepoIdOrderByCreatedAtDesc(repo3.id())).isEmpty();
        } finally {
            releaseFirst.countDown();
        }

        awaitCompleted(repo1.id(), headers);
        awaitCompleted(repo2.id(), headers);

        // Once capacity frees up, repo3 can be ingested cleanly
        ResponseEntity<IngestionJobResponse> retryResp3 = restTemplate.exchange(
                "/api/repos/" + repo3.id() + "/ingest", HttpMethod.POST, new HttpEntity<>(headers),
                IngestionJobResponse.class);
        assertThat(retryResp3.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        awaitCompleted(repo3.id(), headers);
    }

    private RepoResponse createRepo(HttpHeaders headers, String url) {
        ResponseEntity<RepoResponse> resp = restTemplate.exchange(
                "/api/repos",
                HttpMethod.POST,
                new HttpEntity<>(new CreateRepoRequest(url, null, "main", null), headers),
                RepoResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(resp.getBody()).isNotNull();
        return resp.getBody();
    }

    private void awaitCompleted(UUID repoId, HttpHeaders headers) throws InterruptedException {
        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadlineNanos) {
            ResponseEntity<IngestionJobResponse> resp = restTemplate.exchange(
                    "/api/repos/" + repoId + "/status",
                    HttpMethod.GET,
                    new HttpEntity<>(headers),
                    IngestionJobResponse.class);
            if (resp.getStatusCode() == HttpStatus.OK && resp.getBody() != null) {
                if (resp.getBody().status() == IngestionJobStatus.COMPLETED) {
                    return;
                }
                if (resp.getBody().status() == IngestionJobStatus.FAILED) {
                    throw new AssertionError("Job failed unexpectedly: " + resp.getBody().errorMessage());
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Timed out waiting for job completion for repo " + repoId);
    }
}
