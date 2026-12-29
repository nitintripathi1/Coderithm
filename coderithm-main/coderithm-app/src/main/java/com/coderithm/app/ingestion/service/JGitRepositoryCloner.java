package com.coderithm.app.ingestion.service;

import com.coderithm.app.ingestion.config.IngestionProperties;
import org.eclipse.jgit.api.CloneCommand;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.api.errors.InvalidRemoteException;
import org.eclipse.jgit.api.errors.TransportException;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ProgressMonitor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class JGitRepositoryCloner implements GitRepositoryCloner {

    private final IngestionProperties properties;
    private final GitUrlValidator gitUrlValidator;
    private final GitCloneTargetResolver targetResolver;

    public JGitRepositoryCloner(IngestionProperties properties,
                                GitUrlValidator gitUrlValidator,
                                GitCloneTargetResolver targetResolver) {
        this.properties = properties;
        this.gitUrlValidator = gitUrlValidator;
        this.targetResolver = targetResolver;
    }

    @Override
    public ClonedRepository clonePublicRepository(String githubUrl, String branch) {
        String safeGithubUrl = gitUrlValidator.validatePublicGithubUrl(githubUrl);
        String safeBranch = gitUrlValidator.validateBranchName(branch);
        String cloneUri = targetResolver.resolveCloneUri(safeGithubUrl);

        Path workspaceRoot = Path.of(properties.workspaceDir()).toAbsolutePath().normalize();
        Path targetDir = workspaceRoot.resolve("repo-" + UUID.randomUUID()).normalize();
        if (!targetDir.startsWith(workspaceRoot)) {
            throw new IngestionException("Invalid temporary workspace path");
        }

        try {
            Files.createDirectories(workspaceRoot);
            Files.createDirectories(targetDir);

            String commitSha = executeClone(cloneUri, safeBranch, targetDir);
            enforceRepositorySizeLimit(targetDir);

            return new ClonedRepository(targetDir, commitSha);
        } catch (RuntimeException ex) {
            cleanupQuietly(targetDir);
            throw ex;
        } catch (IOException ex) {
            cleanupQuietly(targetDir);
            throw new IngestionException("Failed to prepare temporary workspace for repository clone", ex);
        }
    }

    private String executeClone(String cloneUri, String branch, Path targetDir) {
        Instant deadline = Instant.now().plusSeconds(properties.cloneTimeoutSeconds());
        String branchRef = "refs/heads/" + branch;

        CloneCommand command = Git.cloneRepository()
                .setURI(cloneUri)
                .setDirectory(targetDir.toFile())
                .setBranch(branchRef)
                .setBranchesToClone(List.of(branchRef))
                .setCloneSubmodules(false)
                .setTimeout(properties.cloneTimeoutSeconds())
                .setProgressMonitor(new DeadlineProgressMonitor(deadline));

        if (cloneUri.startsWith("https://")) {
            command.setDepth(1);
        }

        try (Git git = command.call()) {
            String fullBranch = git.getRepository().getFullBranch();
            ObjectId head = git.getRepository().resolve("HEAD");
            if (head == null || fullBranch == null || !branchRef.equals(fullBranch)) {
                throw new IngestionException("Branch '" + branch + "' was not found in repository");
            }
            return head.getName();
        } catch (InvalidRemoteException ex) {
            throw new IngestionException("Repository is inaccessible or does not exist", ex);
        } catch (TransportException ex) {
            if (Thread.currentThread().isInterrupted() || Instant.now().isAfter(deadline)) {
                throw new IngestionException("Repository clone timed out or was interrupted", ex);
            }
            throw new IngestionException("Network or transport failure while cloning repository", ex);
        } catch (GitAPIException ex) {
            throw new IngestionException("Git clone failed for branch '" + branch + "'", ex);
        } catch (IOException ex) {
            throw new IngestionException("Unable to inspect cloned repository HEAD commit", ex);
        } finally {
            if (Thread.currentThread().isInterrupted()) {
                Thread.interrupted();
            }
        }
    }

    private void enforceRepositorySizeLimit(Path targetDir) throws IOException {
        AtomicLong totalBytes = new AtomicLong(0);
        Files.walkFileTree(targetDir, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (Files.isSymbolicLink(dir)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (!Files.isSymbolicLink(file) && attrs.isRegularFile()) {
                            long current = totalBytes.addAndGet(attrs.size());
                            if (current > properties.maxRepoSizeBytes()) {
                                throw new IngestionException("Repository exceeds maximum allowed size limit");
                            }
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
    }

    private void cleanupQuietly(Path targetDir) {
        ClonedRepository.deleteWorkspaceRecursively(targetDir);
    }

    private static final class DeadlineProgressMonitor implements ProgressMonitor {

        private final Instant deadline;

        private DeadlineProgressMonitor(Instant deadline) {
            this.deadline = deadline;
        }

        @Override
        public void start(int totalTasks) {
        }

        @Override
        public void beginTask(String title, int totalWork) {
        }

        @Override
        public void update(int completed) {
        }

        @Override
        public void endTask() {
        }

        @Override
        public boolean isCancelled() {
            return Thread.currentThread().isInterrupted() || Instant.now().isAfter(deadline);
        }

        @Override
        public void showDuration(boolean enabled) {
        }
    }
}
