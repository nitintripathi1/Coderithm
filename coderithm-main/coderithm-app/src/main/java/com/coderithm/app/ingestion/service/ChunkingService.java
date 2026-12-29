package com.coderithm.app.ingestion.service;

import com.coderithm.app.common.util.Sha256Util;
import com.coderithm.app.ingestion.config.IngestionProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ChunkingService {

    private static final Pattern ATX_HEADING_PATTERN = Pattern.compile("^#{1,6}\\s+.+$");
    private static final Pattern FENCE_PATTERN = Pattern.compile("^\\s*(```|~~~).*$");

    private final IngestionProperties properties;

    public ChunkingService(IngestionProperties properties) {
        this.properties = properties;
    }

    public List<ChunkDraft> chunkFile(String filePath, String language, String content, String commitSha) {
        return chunkFile(filePath, language, content, commitSha, false);
    }

    public List<ChunkDraft> chunkFile(String filePath,
                                      String language,
                                      String content,
                                      String commitSha,
                                      boolean includeFilePathHeader) {
        if (content == null || content.isBlank()) {
            return List.of();
        }

        List<String> lines = splitLinesPreservingLineNumbers(content);
        if (lines.isEmpty()) {
            return List.of();
        }

        List<ChunkDraft> drafts = switch (language) {
            case "java" -> chunkJava(filePath, language, lines, commitSha);
            case "markdown" -> chunkMarkdown(filePath, language, lines, commitSha);
            default -> chunkSlidingWindow(filePath, language, lines, 1, lines.size(), commitSha);
        };

        if (!includeFilePathHeader || filePath == null || filePath.isBlank()) {
            return drafts;
        }

        String headerPrefix = ("markdown".equals(language) || "yaml".equals(language) || "properties".equals(language))
                ? "# File: " + filePath + "\n"
                : "// File: " + filePath + "\n";

        return drafts.stream()
                .map(draft -> {
                    String withHeader = headerPrefix + draft.content();
                    return new ChunkDraft(
                            draft.filePath(),
                            draft.language(),
                            draft.startLine(),
                            draft.endLine(),
                            draft.commitSha(),
                            Sha256Util.sha256Hex(withHeader),
                            withHeader);
                })
                .toList();
    }

    List<String> splitLinesPreservingLineNumbers(String content) {
        String normalized = content.replace("\r\n", "\n").replace('\r', '\n');
        if (normalized.endsWith("\n")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isEmpty()) {
            return List.of();
        }
        return Arrays.asList(normalized.split("\n", -1));
    }

    private List<ChunkDraft> chunkJava(String filePath, String language, List<String> lines, String commitSha) {
        List<LineRange> ranges = findJavaLogicalBlocks(lines);
        if (ranges.isEmpty()) {
            return chunkSlidingWindow(filePath, language, lines, 1, lines.size(), commitSha);
        }

        List<ChunkDraft> result = new ArrayList<>();
        int maxLines = properties.chunking().maxChunkLines();
        int maxChars = properties.chunking().maxChunkChars();

        for (LineRange range : ranges) {
            if (isRangeBlank(lines, range.startLine(), range.endLine())) {
                continue;
            }
            int lineCount = range.endLine() - range.startLine() + 1;
            int charCount = countChars(lines, range.startLine(), range.endLine());
            if (lineCount <= maxLines && charCount <= maxChars) {
                result.add(buildChunk(filePath, language, lines, range.startLine(), range.endLine(), commitSha));
            } else {
                result.addAll(chunkSlidingWindow(
                        filePath, language, lines, range.startLine(), range.endLine(), commitSha));
            }
        }
        return result;
    }

    private List<LineRange> findJavaLogicalBlocks(List<String> lines) {
        List<LineRange> blocks = new ArrayList<>();
        int maxLines = properties.chunking().maxChunkLines();

        int blockStart = 1;
        int braceDepth = 0;
        boolean inBlockComment = false;

        for (int i = 0; i < lines.size(); i++) {
            int lineNum = i + 1;
            String line = lines.get(i);
            int prevDepth = braceDepth;

            ScanState state = scanBracesOutsideLiteralsAndComments(line, braceDepth, inBlockComment);
            braceDepth = state.braceDepth();
            inBlockComment = state.inBlockComment();

            // Close a top-level or class-member block when returning to depth 0 or depth 1
            boolean closedTopLevel = prevDepth > 0 && braceDepth == 0;
            boolean closedMember = prevDepth > 1 && braceDepth == 1 && (lineNum - blockStart + 1) >= 8;
            boolean reachedSoftLimit = braceDepth <= 1 && (lineNum - blockStart + 1) >= maxLines;

            if ((closedTopLevel || closedMember || reachedSoftLimit) && lineNum >= blockStart) {
                blocks.add(new LineRange(blockStart, lineNum));
                blockStart = lineNum + 1;
            }
        }

        if (blockStart <= lines.size()) {
            blocks.add(new LineRange(blockStart, lines.size()));
        }
        return blocks;
    }

    private ScanState scanBracesOutsideLiteralsAndComments(String line, int depth, boolean inBlockComment) {
        boolean inString = false;
        boolean inChar = false;
        boolean escaped = false;

        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            char next = (i + 1 < line.length()) ? line.charAt(i + 1) : '\0';

            if (inBlockComment) {
                if (c == '*' && next == '/') {
                    inBlockComment = false;
                    i++;
                }
                continue;
            }
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (inChar) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '\'') {
                    inChar = false;
                }
                continue;
            }

            if (c == '/' && next == '/') {
                break;
            }
            if (c == '/' && next == '*') {
                inBlockComment = true;
                i++;
                continue;
            }
            if (c == '"') {
                inString = true;
                continue;
            }
            if (c == '\'') {
                inChar = true;
                continue;
            }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth = Math.max(0, depth - 1);
            }
        }
        return new ScanState(depth, inBlockComment);
    }

    private List<ChunkDraft> chunkMarkdown(String filePath, String language, List<String> lines, String commitSha) {
        List<LineRange> sections = new ArrayList<>();
        int sectionStart = 1;
        String activeFence = null;

        for (int i = 0; i < lines.size(); i++) {
            int lineNum = i + 1;
            String line = lines.get(i);

            Matcher fenceMatcher = FENCE_PATTERN.matcher(line);
            if (fenceMatcher.matches()) {
                String marker = fenceMatcher.group(1);
                if (activeFence == null) {
                    activeFence = marker;
                } else if (activeFence.equals(marker)) {
                    activeFence = null;
                }
                continue;
            }

            if (activeFence == null && lineNum > sectionStart && ATX_HEADING_PATTERN.matcher(line).matches()) {
                sections.add(new LineRange(sectionStart, lineNum - 1));
                sectionStart = lineNum;
            }
        }
        if (sectionStart <= lines.size()) {
            sections.add(new LineRange(sectionStart, lines.size()));
        }

        List<ChunkDraft> result = new ArrayList<>();
        int maxLines = properties.chunking().maxChunkLines();
        int maxChars = properties.chunking().maxChunkChars();

        for (LineRange section : sections) {
            if (isRangeBlank(lines, section.startLine(), section.endLine())) {
                continue;
            }
            int lineCount = section.endLine() - section.startLine() + 1;
            int charCount = countChars(lines, section.startLine(), section.endLine());
            if (lineCount <= maxLines && charCount <= maxChars) {
                result.add(buildChunk(filePath, language, lines, section.startLine(), section.endLine(), commitSha));
            } else {
                result.addAll(chunkSlidingWindow(
                        filePath, language, lines, section.startLine(), section.endLine(), commitSha));
            }
        }
        return result;
    }

    private List<ChunkDraft> chunkSlidingWindow(String filePath,
                                                String language,
                                                List<String> lines,
                                                int rangeStart,
                                                int rangeEnd,
                                                String commitSha) {
        List<ChunkDraft> chunks = new ArrayList<>();
        int maxLines = properties.chunking().maxChunkLines();
        int overlapLines = properties.chunking().overlapLines();
        int maxChars = properties.chunking().maxChunkChars();

        int cursor = rangeStart;
        while (cursor <= rangeEnd) {
            String singleLine = lines.get(cursor - 1);
            if (singleLine.length() > maxChars) {
                for (int offset = 0; offset < singleLine.length(); offset += maxChars) {
                    int endOffset = Math.min(singleLine.length(), offset + maxChars);
                    String slice = singleLine.substring(offset, endOffset);
                    if (!slice.isBlank()) {
                        chunks.add(new ChunkDraft(
                                filePath,
                                language,
                                cursor,
                                cursor,
                                commitSha,
                                Sha256Util.sha256Hex(slice),
                                slice));
                    }
                }
                cursor++;
                continue;
            }

            int end = cursor;
            int charTotal = singleLine.length();
            while (end < rangeEnd && (end - cursor + 1) < maxLines) {
                int nextLineLength = lines.get(end).length() + 1;
                if (charTotal + nextLineLength > maxChars) {
                    break;
                }
                charTotal += nextLineLength;
                end++;
            }

            if (!isRangeBlank(lines, cursor, end)) {
                chunks.add(buildChunk(filePath, language, lines, cursor, end, commitSha));
            }

            if (end >= rangeEnd) {
                break;
            }

            int windowSize = end - cursor + 1;
            int effectiveOverlap = Math.min(overlapLines, Math.max(0, windowSize - 1));
            int nextCursor = end - effectiveOverlap + 1;
            cursor = Math.max(cursor + 1, nextCursor);
        }

        return chunks;
    }

    private ChunkDraft buildChunk(String filePath,
                                  String language,
                                  List<String> lines,
                                  int startLine,
                                  int endLine,
                                  String commitSha) {
        StringBuilder sb = new StringBuilder();
        for (int lineNum = startLine; lineNum <= endLine; lineNum++) {
            if (lineNum > startLine) {
                sb.append('\n');
            }
            sb.append(lines.get(lineNum - 1));
        }
        String chunkContent = sb.toString();
        return new ChunkDraft(
                filePath,
                language,
                startLine,
                endLine,
                commitSha,
                Sha256Util.sha256Hex(chunkContent),
                chunkContent
        );
    }

    private boolean isRangeBlank(List<String> lines, int startLine, int endLine) {
        for (int i = startLine; i <= endLine; i++) {
            if (!lines.get(i - 1).isBlank()) {
                return false;
            }
        }
        return true;
    }

    private int countChars(List<String> lines, int startLine, int endLine) {
        int total = 0;
        for (int i = startLine; i <= endLine; i++) {
            total += lines.get(i - 1).length() + 1;
        }
        return total;
    }

    private record LineRange(int startLine, int endLine) {
    }

    private record ScanState(int braceDepth, boolean inBlockComment) {
    }

    public record ChunkDraft(
            String filePath,
            String language,
            int startLine,
            int endLine,
            String commitSha,
            String contentHash,
            String content
    ) {
    }
}
