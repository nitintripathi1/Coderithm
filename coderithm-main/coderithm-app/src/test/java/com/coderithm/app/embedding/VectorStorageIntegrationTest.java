package com.coderithm.app.embedding;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.embedding.domain.VectorChunkMatch;
import com.coderithm.app.embedding.service.EmbeddingException;
import com.coderithm.app.embedding.service.IncompatibleEmbeddingModelException;
import com.coderithm.app.embedding.service.VectorStorageService;
import com.coderithm.app.ingestion.IngestionIntegrationTest;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(IngestionIntegrationTest.LocalGitResolverConfig.class)
@TestPropertySource(properties = {
        "coderithm.ingestion.workspace-dir=${java.io.tmpdir}/coderithm-vec-ws-${random.uuid}"
})
class VectorStorageIntegrationTest extends AbstractIntegrationTest {

    @TempDir
    Path tempDir;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private IngestionIntegrationTest.LocalGitResolverConfig.RoutingTargetResolver targetResolver;

    @Autowired
    private DeterministicTestEmbeddingModel embeddingModel;

    @Autowired
    private VectorStorageService vectorStorageService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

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
        codeChunkRepository.deleteAll();
        indexedFileRepository.deleteAll();
        jobRepository.deleteAll();
        repoJpaRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void embedsInBatchesStores768DimVectorsAndReusesDuplicateContentHashes() throws Exception {
        Path origin = tempDir.resolve("origin-batch-dedup");
        String sharedContent = "public class SharedTemplate { public String ping() { return \"pong\"; } }\n";

        try (Git git = Git.init().setDirectory(origin.toFile()).setInitialBranch("main").call()) {
            // 18 unique files (> batchSize 16) + 2 duplicate files sharing exact same content
            for (int i = 1; i <= 18; i++) {
                Files.writeString(origin.resolve("Service" + i + ".java"),
                        "public class Service" + i + " { public int id() { return " + i + "; } }\n");
            }
            Files.writeString(origin.resolve("DuplicateA.java"), sharedContent);
            Files.writeString(origin.resolve("DuplicateB.java"), sharedContent);

            git.add().addFilepattern(".").call();
            git.commit().setMessage("Batch and duplicate content commit").setAuthor("Dev", "dev@coderithm.io").call();
        }

        String githubUrl = "https://github.com/acme/batch-dedup";
        targetResolver.register(githubUrl, origin.toUri().toString());

        AuthResponse owner = registerUser("vec-batch@coderithm.io", "Vec User");
        RepoResponse repo = registerRepo(owner.accessToken(), githubUrl);

        ingestAndWait(repo.id(), owner.accessToken(), false);

        // 20 chunks stored, but only 19 unique content hashes were embedded in batches of [16, 3]
        assertThat(codeChunkRepository.countByRepoId(repo.id())).isEqualTo(20);
        assertThat(vectorStorageService.countByRepoId(repo.id())).isEqualTo(20);
        assertThat(embeddingModel.getRecordedBatchSizes()).containsExactly(16, 3);
        assertThat(embeddingModel.getRecordedTexts()).hasSize(19);

        Integer dimsCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chunk_embeddings WHERE repo_id = ? AND embedding_dimensions = 768 AND embedding_model = 'text-embedding-004'",
                Integer.class,
                repo.id());
        assertThat(dimsCount).isEqualTo(20);

        // Incremental re-run with no changes triggers 0 embedding calls
        embeddingModel.reset();
        ingestAndWait(repo.id(), owner.accessToken(), false);
        assertThat(embeddingModel.getRecordedTexts()).isEmpty();

        // Adding a new file whose content matches sharedContent reuses stored pgvector embedding (0 API calls)
        try (Git git = Git.open(origin.toFile())) {
            Files.writeString(origin.resolve("DuplicateC.java"), sharedContent);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Add duplicate C").setAuthor("Dev", "dev@coderithm.io").call();
        }
        embeddingModel.reset();
        ingestAndWait(repo.id(), owner.accessToken(), false);
        assertThat(vectorStorageService.countByRepoId(repo.id())).isEqualTo(21);
        assertThat(embeddingModel.getRecordedTexts()).isEmpty();
    }

    @Test
    void enforcesRepositoryIsolationMetadataFilteringAndCosineRetrieval() throws Exception {
        Path repoADir = tempDir.resolve("repo-a");
        try (Git git = Git.init().setDirectory(repoADir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repoADir.resolve("JwtAuthService.java"),
                    "public class JwtAuthService { public String verifyJwtTokenSignature() { return \"verified\"; } }\n");
            Files.writeString(repoADir.resolve("BillingCalculator.java"),
                    "public class BillingCalculator { public double calculateInvoiceTax() { return 0.2; } }\n");
            Files.writeString(repoADir.resolve("AUTH_NOTES.md"),
                    "# JWT Token Verification\nVerify JWT token signature and expiration.\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Repo A commit").setAuthor("Dev", "dev@coderithm.io").call();
        }

        Path repoBDir = tempDir.resolve("repo-b");
        try (Git git = Git.init().setDirectory(repoBDir.toFile()).setInitialBranch("main").call()) {
            Files.writeString(repoBDir.resolve("SecretJwtVault.java"),
                    "public class SecretJwtVault { public String verifyJwtTokenSignature() { return \"repoB\"; } }\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("Repo B commit").setAuthor("Dev", "dev@coderithm.io").call();
        }

        AuthResponse user = registerUser("retrieval@coderithm.io", "Search User");
        String urlA = "https://github.com/acme/search-a";
        String urlB = "https://github.com/acme/search-b";
        targetResolver.register(urlA, repoADir.toUri().toString());
        targetResolver.register(urlB, repoBDir.toUri().toString());

        RepoResponse repoA = registerRepo(user.accessToken(), urlA);
        RepoResponse repoB = registerRepo(user.accessToken(), urlB);

        ingestAndWait(repoA.id(), user.accessToken(), false);
        ingestAndWait(repoB.id(), user.accessToken(), false);

        // Search inside Repo A: must rank JWT chunk top and NEVER return Repo B chunks
        List<VectorChunkMatch> results = vectorStorageService.similaritySearch(
                repoA.id(), "verify jwt token signature", 5, null);

        assertThat(results).hasSize(3);
        assertThat(results).allSatisfy(m -> {
            assertThat(m.repoId()).isEqualTo(repoA.id());
            assertThat(m.embeddingModel()).isEqualTo("text-embedding-004");
            assertThat(m.commitSha()).matches("^[0-9a-f]{40}$");
            assertThat(m.metadata()).containsEntry("repo_id", repoA.id().toString());
        });
        assertThat(results.getFirst().filePath()).isIn("JwtAuthService.java", "AUTH_NOTES.md");

        // Metadata filtering by language=markdown
        List<VectorChunkMatch> markdownOnly = vectorStorageService.similaritySearch(
                repoA.id(), "verify jwt token signature", 5, Map.of("language", "markdown"));
        assertThat(markdownOnly).hasSize(1);
        assertThat(markdownOnly.getFirst().filePath()).isEqualTo("AUTH_NOTES.md");
        assertThat(markdownOnly.getFirst().startLine()).isEqualTo(1);
        assertThat(markdownOnly.getFirst().endLine()).isEqualTo(2);

        // Repository vector deletion via VectorStorageService removes Repo B vectors without affecting Repo A
        int deletedB = vectorStorageService.deleteByRepoId(repoB.id());
        assertThat(deletedB).isEqualTo(1);
        assertThat(vectorStorageService.countByRepoId(repoB.id())).isZero();
        assertThat(vectorStorageService.countByRepoId(repoA.id())).isEqualTo(3);

        // Deleting Repo A via REST API cascades to delete its vectors too
        ResponseEntity<Void> deleteResp = restTemplate.exchange(
                "/api/repos/" + repoA.id(),
                HttpMethod.DELETE,
                new HttpEntity<>(bearerHeaders(user.accessToken())),
                Void.class);
        assertThat(deleteResp.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(vectorStorageService.countByRepoId(repoA.id())).isZero();
    }

    @Test
    void apiFailureLeavesVectorsConsistentAndPreventsSilentModelMixing() throws Exception {
        Path origin = tempDir.resolve("origin-model-guard");
        try (Git git = Git.init().setDirectory(origin.toFile()).setInitialBranch("main").call()) {
            Files.writeString(origin.resolve("App.java"), "public class App { int v = 1; }\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("V1").setAuthor("Dev", "dev@coderithm.io").call();
        }

        String githubUrl = "https://github.com/acme/model-guard";
        targetResolver.register(githubUrl, origin.toUri().toString());

        AuthResponse user = registerUser("guard@coderithm.io", "Guard User");
        RepoResponse repo = registerRepo(user.accessToken(), githubUrl);

        ingestAndWait(repo.id(), user.accessToken(), false);
        assertThat(vectorStorageService.countByRepoId(repo.id())).isEqualTo(1);

        // Simulate embedding API failure on next commit -> job fails, old vectors preserved
        try (Git git = Git.open(origin.toFile())) {
            Files.writeString(origin.resolve("App.java"), "public class App { int v = 2; }\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("V2").setAuthor("Dev", "dev@coderithm.io").call();
        }
        embeddingModel.failNextCallWith(new EmbeddingException("Simulated Gemini 503 failure"));
        IngestionJobResponse failed = ingestAndWait(repo.id(), user.accessToken(), false);
        assertThat(failed.status()).isEqualTo(IngestionJobStatus.FAILED);
        assertThat(failed.errorMessage()).contains("Simulated Gemini 503 failure");
        assertThat(vectorStorageService.countByRepoId(repo.id())).isEqualTo(1);

        // Simulate repository having vectors from an incompatible embedding model
        jdbcTemplate.update(
                "UPDATE chunk_embeddings SET embedding_model = 'legacy-embedding-001' WHERE repo_id = ?",
                repo.id());

        assertThatThrownBy(() -> vectorStorageService.similaritySearch(repo.id(), "app", 3, null))
                .isInstanceOf(IncompatibleEmbeddingModelException.class)
                .hasMessageContaining("legacy-embedding-001");

        // Incremental ingest must refuse to mix incompatible models
        IngestionJobResponse mismatchFail = ingestAndWait(repo.id(), user.accessToken(), false);
        assertThat(mismatchFail.status()).isEqualTo(IngestionJobStatus.FAILED);
        assertThat(mismatchFail.errorMessage()).contains("legacy-embedding-001");

        // Full reindex cleanly replaces vectors with the current model
        IngestionJobResponse reindexed = ingestAndWait(repo.id(), user.accessToken(), true);
        assertThat(reindexed.status()).isEqualTo(IngestionJobStatus.COMPLETED);
        assertThat(vectorStorageService.findDistinctModelsByRepoId(repo.id()))
                .containsExactly("text-embedding-004");
    }

    private IngestionJobResponse ingestAndWait(UUID repoId, String accessToken, boolean reindex)
            throws InterruptedException {
        String path = reindex ? "/api/repos/" + repoId + "/reindex" : "/api/repos/" + repoId + "/ingest";
        ResponseEntity<IngestionJobResponse> resp = restTemplate.exchange(
                path, HttpMethod.POST, new HttpEntity<>(bearerHeaders(accessToken)), IngestionJobResponse.class);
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
                if (status == IngestionJobStatus.COMPLETED || status == IngestionJobStatus.FAILED) {
                    return statusResp.getBody();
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
