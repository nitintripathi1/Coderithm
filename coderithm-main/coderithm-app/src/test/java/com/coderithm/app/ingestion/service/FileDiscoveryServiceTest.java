package com.coderithm.app.ingestion.service;

import com.coderithm.app.ingestion.config.IngestionProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileDiscoveryServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void filtersExcludedDirectoriesBinaryFilesOversizedFilesAndSupportsExpectedLanguages() throws Exception {
        IngestionProperties props = new IngestionProperties(
                tempDir.toString(), 30, 50_000_000L, 100L, 100, 1, 1, 2, null,
                new IngestionProperties.ChunkingProperties(80, 15, 4000));
        FileDiscoveryService service = new FileDiscoveryService(props);

        Path repo = tempDir.resolve("repo");
        Files.createDirectories(repo.resolve(".git"));
        Files.createDirectories(repo.resolve("node_modules/pkg"));
        Files.createDirectories(repo.resolve("target/classes"));
        Files.createDirectories(repo.resolve("build"));
        Files.createDirectories(repo.resolve("dist"));
        Files.createDirectories(repo.resolve(".gradle"));
        Files.createDirectories(repo.resolve("vendor"));
        Files.createDirectories(repo.resolve("src/main/java"));
        Files.createDirectories(repo.resolve("docs"));

        // Excluded directories
        Files.writeString(repo.resolve(".git/config"), "[core]");
        Files.writeString(repo.resolve("node_modules/pkg/index.js"), "console.log(1);");
        Files.writeString(repo.resolve("target/classes/App.java"), "class App {}");
        Files.writeString(repo.resolve("build/out.js"), "var x=1;");
        Files.writeString(repo.resolve("dist/bundle.js"), "var x=1;");
        Files.writeString(repo.resolve(".gradle/cache.txt"), "cache");
        Files.writeString(repo.resolve("vendor/lib.go"), "package lib");

        // Included files
        Files.writeString(repo.resolve("src/main/java/Hello.java"), "public class Hello {}");
        Files.writeString(repo.resolve("docs/README.md"), "# Coderithm");
        Files.writeString(repo.resolve("app.py"), "print('hi')");
        Files.writeString(repo.resolve("schema.sql"), "SELECT 1;");

        // Filtered files in included directories
        Files.write(repo.resolve("logo.png"), new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47});
        Files.write(repo.resolve("disguised-binary.txt"), new byte[]{'a', 'b', 0x00, 'c'});
        Files.writeString(repo.resolve("app.min.js"), "function a(){}");
        Files.writeString(repo.resolve("too-big.txt"), "x".repeat(200));

        FileDiscoveryService.DiscoveryResult result = service.discover(repo);

        assertThat(result.acceptedFiles())
                .extracting(FileDiscoveryService.DiscoveredFile::relativePath)
                .containsExactlyInAnyOrder(
                        "src/main/java/Hello.java",
                        "docs/README.md",
                        "app.py",
                        "schema.sql");

        assertThat(result.acceptedFiles())
                .extracting(FileDiscoveryService.DiscoveredFile::language)
                .containsExactlyInAnyOrder("java", "markdown", "python", "sql");

        assertThat(result.skippedFiles())
                .extracting(FileDiscoveryService.SkippedFile::relativePath, FileDiscoveryService.SkippedFile::reason)
                .contains(
                        org.assertj.core.groups.Tuple.tuple("logo.png", "BINARY_OR_ASSET_FILE"),
                        org.assertj.core.groups.Tuple.tuple("disguised-binary.txt", "BINARY_FILE"),
                        org.assertj.core.groups.Tuple.tuple("app.min.js", "GENERATED_FILE"),
                        org.assertj.core.groups.Tuple.tuple("too-big.txt", "FILE_TOO_LARGE"));
    }

    @Test
    void enforcesMaxFileCountLimit() throws Exception {
        IngestionProperties props = new IngestionProperties(
                tempDir.toString(), 30, 50_000_000L, 10_000L, 2, 1, 1, 2, null,
                new IngestionProperties.ChunkingProperties(80, 15, 4000));
        FileDiscoveryService service = new FileDiscoveryService(props);

        Path repo = tempDir.resolve("many-files");
        Files.createDirectories(repo);
        Files.writeString(repo.resolve("a.txt"), "a");
        Files.writeString(repo.resolve("b.txt"), "b");
        Files.writeString(repo.resolve("c.txt"), "c");

        assertThatThrownBy(() -> service.discover(repo))
                .isInstanceOf(IngestionException.class)
                .hasMessageContaining("maximum allowed file count");
    }
}
