package com.coderithm.app.ingestion.service;

import com.coderithm.app.common.util.Sha256Util;
import com.coderithm.app.ingestion.config.IngestionProperties;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChunkingServiceTest {

    private final IngestionProperties defaultProps = new IngestionProperties(
            "/tmp/ws", 30, 50_000_000L, 512_000L, 5000, 1, 1, 2, null,
            new IngestionProperties.ChunkingProperties(25, 5, 1000));

    private final ChunkingService chunkingService = new ChunkingService(defaultProps);

    @Test
    void handlesEmptyFilesAndFilesWithoutTrailingNewline() {
        assertThat(chunkingService.chunkFile("Empty.java", "java", "", "abc123")).isEmpty();
        assertThat(chunkingService.chunkFile("Blank.md", "markdown", "   \n  \n", "abc123")).isEmpty();

        List<ChunkingService.ChunkDraft> noTrailingNewline = chunkingService.chunkFile(
                "notes.txt", "text", "line one\nline two", "abc123");
        assertThat(noTrailingNewline).hasSize(1);
        ChunkingService.ChunkDraft chunk = noTrailingNewline.getFirst();
        assertThat(chunk.startLine()).isEqualTo(1);
        assertThat(chunk.endLine()).isEqualTo(2);
        assertThat(chunk.content()).isEqualTo("line one\nline two");
        assertThat(chunk.contentHash()).isEqualTo(Sha256Util.sha256Hex("line one\nline two"));
        assertThat(chunk.commitSha()).isEqualTo("abc123");
    }

    @Test
    void chunksJavaByLogicalBlocksWithExactLineNumbers() {
        String javaSource = """
                package com.example;

                public class Calculator {
                    public int add(int a, int b) {
                        int sum = a + b;
                        int x = 1;
                        int y = 2;
                        int z = 3;
                        int w = 4;
                        return sum + x + y + z + w;
                    }

                    public int subtract(int a, int b) {
                        int diff = a - b;
                        int x = 1;
                        int y = 2;
                        int z = 3;
                        int w = 4;
                        return diff + x + y + z + w;
                    }
                }
                """;

        List<ChunkingService.ChunkDraft> chunks = chunkingService.chunkFile(
                "src/main/java/com/example/Calculator.java", "java", javaSource, "commit1");

        assertThat(chunks).hasSizeGreaterThanOrEqualTo(2);
        assertThat(chunks.getFirst().startLine()).isEqualTo(1);
        assertThat(chunks.getFirst().language()).isEqualTo("java");
        assertThat(chunks).allSatisfy(c -> {
            assertThat(c.startLine()).isGreaterThanOrEqualTo(1);
            assertThat(c.endLine()).isGreaterThanOrEqualTo(c.startLine());
            assertThat(c.contentHash()).hasSize(64);
        });
        assertThat(chunks.getLast().endLine()).isEqualTo(21);
    }

    @Test
    void chunksMarkdownByHeadingsWithoutSplittingFencedCodeBlocks() {
        String markdown = """
                # Overview
                Intro line.

                ```markdown
                # Heading Inside Code Block Should Not Split
                code line
                ```

                ## Architecture
                Details here.
                """;

        List<ChunkingService.ChunkDraft> chunks = chunkingService.chunkFile(
                "README.md", "markdown", markdown, "commit2");

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).startLine()).isEqualTo(1);
        assertThat(chunks.get(0).endLine()).isEqualTo(8);
        assertThat(chunks.get(0).content()).contains("# Heading Inside Code Block Should Not Split");

        assertThat(chunks.get(1).startLine()).isEqualTo(9);
        assertThat(chunks.get(1).endLine()).isEqualTo(10);
        assertThat(chunks.get(1).content()).startsWith("## Architecture");
    }

    @Test
    void handlesVeryLongSingleLinesAndSlidingWindowForLargeFiles() {
        String longLine = "x".repeat(2500);
        List<ChunkingService.ChunkDraft> longLineChunks = chunkingService.chunkFile(
                "minified.json", "json", longLine, "commit3");
        assertThat(longLineChunks).hasSize(3);
        assertThat(longLineChunks).allSatisfy(c -> {
            assertThat(c.startLine()).isEqualTo(1);
            assertThat(c.endLine()).isEqualTo(1);
            assertThat(c.content().length()).isLessThanOrEqualTo(1000);
        });

        StringBuilder largeFile = new StringBuilder();
        for (int i = 1; i <= 70; i++) {
            largeFile.append("line ").append(i).append('\n');
        }
        List<ChunkingService.ChunkDraft> windowChunks = chunkingService.chunkFile(
                "app.py", "python", largeFile.toString(), "commit4");
        assertThat(windowChunks).hasSizeGreaterThanOrEqualTo(3);
        assertThat(windowChunks.getFirst().startLine()).isEqualTo(1);
        assertThat(windowChunks.getLast().endLine()).isEqualTo(70);
        assertThat(windowChunks.get(1).startLine()).isLessThanOrEqualTo(windowChunks.get(0).endLine());
    }
}
