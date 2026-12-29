package com.coderithm.app.ingestion.service;

import com.coderithm.app.ingestion.config.IngestionProperties;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JGitRepositoryClonerTest {

    @TempDir
    Path tempDir;

    @Test
    void clonesLocalGitRepositoryCapturesCommitAndCleansUpWorkspace() throws Exception {
        Path originRepo = createSampleGitRepo("origin", "main", "public class App {}\n");
        Path workspaceRoot = tempDir.resolve("workspaces");

        IngestionProperties props = new IngestionProperties(
                workspaceRoot.toString(), 30, 10_000_000L, 512_000L, 100, 1, 1, 2, null,
                new IngestionProperties.ChunkingProperties(80, 15, 4000));

        GitCloneTargetResolver resolver = url -> originRepo.toUri().toString();
        JGitRepositoryCloner cloner = new JGitRepositoryCloner(props, new GitUrlValidator(), resolver);

        Path clonedWorkspacePath;
        try (ClonedRepository cloned = cloner.clonePublicRepository("https://github.com/acme/demo", "main")) {
            clonedWorkspacePath = cloned.getWorkspaceDir();
            assertThat(Files.exists(clonedWorkspacePath.resolve("App.java"))).isTrue();
            assertThat(cloned.getCommitSha()).matches("^[0-9a-f]{40}$");
            assertThat(clonedWorkspacePath.getFileName().toString()).startsWith("repo-");
            assertThat(clonedWorkspacePath.toString()).doesNotContain("demo");
        }

        assertThat(Files.exists(clonedWorkspacePath)).isFalse();
    }

    @Test
    void missingBranchFailsAndLeavesNoTempWorkspaceBehind() throws Exception {
        Path originRepo = createSampleGitRepo("missing-branch", "main", "hello\n");
        Path workspaceRoot = tempDir.resolve("workspaces");

        IngestionProperties props = new IngestionProperties(
                workspaceRoot.toString(), 30, 10_000_000L, 512_000L, 100, 1, 1, 2, null,
                new IngestionProperties.ChunkingProperties(80, 15, 4000));

        GitCloneTargetResolver resolver = url -> originRepo.toUri().toString();
        JGitRepositoryCloner cloner = new JGitRepositoryCloner(props, new GitUrlValidator(), resolver);

        assertThatThrownBy(() -> cloner.clonePublicRepository("https://github.com/acme/demo", "nonexistent"))
                .isInstanceOf(IngestionException.class);

        if (Files.exists(workspaceRoot)) {
            try (var stream = Files.list(workspaceRoot)) {
                assertThat(stream.count()).isZero();
            }
        }
    }

    @Test
    void inaccessibleRepositoryThrowsIngestionExceptionAndCleansUp() throws Exception {
        Path missingRepo = tempDir.resolve("does-not-exist");
        Path workspaceRoot = tempDir.resolve("workspaces");

        IngestionProperties props = new IngestionProperties(
                workspaceRoot.toString(), 30, 10_000_000L, 512_000L, 100, 1, 1, 2, null,
                new IngestionProperties.ChunkingProperties(80, 15, 4000));

        GitCloneTargetResolver resolver = url -> missingRepo.toUri().toString();
        JGitRepositoryCloner cloner = new JGitRepositoryCloner(props, new GitUrlValidator(), resolver);

        assertThatThrownBy(() -> cloner.clonePublicRepository("https://github.com/acme/missing", "main"))
                .isInstanceOf(IngestionException.class);

        if (Files.exists(workspaceRoot)) {
            try (var stream = Files.list(workspaceRoot)) {
                assertThat(stream.count()).isZero();
            }
        }
    }

    @Test
    void rejectsRepositoryExceedingMaxSizeLimitAndCleansUp() throws Exception {
        String largeContent = "a".repeat(20_000);
        Path originRepo = createSampleGitRepo("oversized", "main", largeContent);
        Path workspaceRoot = tempDir.resolve("workspaces");

        IngestionProperties props = new IngestionProperties(
                workspaceRoot.toString(), 30, 1_000L, 512_000L, 100, 1, 1, 2, null,
                new IngestionProperties.ChunkingProperties(80, 15, 4000));

        GitCloneTargetResolver resolver = url -> originRepo.toUri().toString();
        JGitRepositoryCloner cloner = new JGitRepositoryCloner(props, new GitUrlValidator(), resolver);

        assertThatThrownBy(() -> cloner.clonePublicRepository("https://github.com/acme/oversized", "main"))
                .isInstanceOf(IngestionException.class)
                .hasMessageContaining("size limit");

        try (var stream = Files.list(workspaceRoot)) {
            assertThat(stream.count()).isZero();
        }
    }

    private Path createSampleGitRepo(String name, String branch, String content) throws Exception {
        Path repoDir = tempDir.resolve(name);
        try (Git git = Git.init().setDirectory(repoDir.toFile()).setInitialBranch(branch).call()) {
            Files.writeString(repoDir.resolve("App.java"), content);
            git.add().addFilepattern(".").call();
            RevCommit commit = git.commit()
                    .setMessage("Initial commit")
                    .setAuthor("Test", "test@coderithm.io")
                    .call();
            assertThat(commit.getId()).isNotNull();
        }
        return repoDir;
    }
}
