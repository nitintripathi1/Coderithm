package com.coderithm.app.ingestion.service;

import org.eclipse.jgit.lib.RepositoryCache;
import org.eclipse.jgit.storage.file.WindowCacheConfig;
import org.eclipse.jgit.util.FileUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.EnumSet;

public final class ClonedRepository implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ClonedRepository.class);

    private final Path workspaceDir;
    private final String commitSha;

    public ClonedRepository(Path workspaceDir, String commitSha) {
        this.workspaceDir = workspaceDir;
        this.commitSha = commitSha;
    }

    public Path getWorkspaceDir() {
        return workspaceDir;
    }

    public String getCommitSha() {
        return commitSha;
    }

    @Override
    public void close() {
        deleteWorkspaceRecursively(workspaceDir);
    }

    static void deleteWorkspaceRecursively(Path workspaceDir) {
        if (workspaceDir == null || !Files.exists(workspaceDir)) {
            return;
        }
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                makeWritableAndDelete(workspaceDir);
                if (!Files.exists(workspaceDir)) {
                    return;
                }
            } catch (IOException ex) {
                log.debug("Cleanup attempt {} failed for temporary workspace: {}", attempt, ex.getMessage());
                if (attempt == 1) {
                    // Release any cached JGit packfile/window handles (required on Windows)
                    RepositoryCache.clear();
                    new WindowCacheConfig().install();
                }
            }
            try {
                Thread.sleep(50L * attempt);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (Files.exists(workspaceDir)) {
            log.warn("Unable to fully delete temporary ingestion workspace");
        }
    }

    private static void makeWritableAndDelete(Path rootDir) throws IOException {
        Files.walkFileTree(rootDir, EnumSet.noneOf(FileVisitOption.class), Integer.MAX_VALUE,
                new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                        file.toFile().setWritable(true);
                        Files.deleteIfExists(file);
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                        if (exc != null) {
                            throw exc;
                        }
                        dir.toFile().setWritable(true);
                        Files.deleteIfExists(dir);
                        return FileVisitResult.CONTINUE;
                    }
                });
        if (Files.exists(rootDir)) {
            FileUtils.delete(rootDir.toFile(), FileUtils.RECURSIVE | FileUtils.RETRY);
        }
    }
}
