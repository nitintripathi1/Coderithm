package com.coderithm.app.rag.service;

import com.coderithm.app.rag.domain.Citation;
import com.coderithm.app.rag.domain.RetrievedChunk;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
public class CitationResolver {

    public static final String INSUFFICIENT_CONTEXT_FALLBACK =
            "The retrieved repository context does not contain enough information to answer this question.";

    private final ObjectMapper objectMapper;

    public CitationResolver(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public ResolvedAnswer resolve(String rawModelOutput, List<RetrievedChunk> retrievedChunks) {
        Map<UUID, RetrievedChunk> chunksById = new LinkedHashMap<>();
        if (retrievedChunks != null) {
            for (RetrievedChunk chunk : retrievedChunks) {
                chunksById.put(chunk.chunkId(), chunk);
            }
        }

        if (chunksById.isEmpty()) {
            return new ResolvedAnswer(INSUFFICIENT_CONTEXT_FALLBACK, false, List.of());
        }

        String candidateJson = extractJsonObject(rawModelOutput);
        if (candidateJson != null) {
            try {
                ModelRagPayload payload = objectMapper.readValue(candidateJson, ModelRagPayload.class);
                boolean sufficient = Boolean.TRUE.equals(payload.sufficientContext());
                String answer = payload.answer() != null ? payload.answer().trim() : "";

                if (!sufficient) {
                    String safeAnswer = answer.isBlank() ? INSUFFICIENT_CONTEXT_FALLBACK : answer;
                    return new ResolvedAnswer(safeAnswer, false, List.of());
                }

                List<Citation> citations = resolveCitedIds(payload.citedChunkIds(), chunksById);
                if (answer.isBlank()) {
                    return new ResolvedAnswer(INSUFFICIENT_CONTEXT_FALLBACK, false, List.of());
                }
                return new ResolvedAnswer(answer, true, citations);
            } catch (JsonProcessingException ignored) {
                // Fall back to safe plain-text handling below with zero fabricated citations.
            }
        }

        String plainText = rawModelOutput == null ? "" : rawModelOutput.trim();
        if (plainText.isBlank()) {
            return new ResolvedAnswer(INSUFFICIENT_CONTEXT_FALLBACK, false, List.of());
        }
        return new ResolvedAnswer(plainText, false, List.of());
    }

    public ResolvedAnswer resolveStreaming(String streamedAnswer,
                                           String metadataJson,
                                           List<RetrievedChunk> retrievedChunks) {
        Map<UUID, RetrievedChunk> chunksById = indexChunks(retrievedChunks);
        String safeAnswer = streamedAnswer != null ? streamedAnswer.trim() : "";

        if (chunksById.isEmpty()) {
            return new ResolvedAnswer(INSUFFICIENT_CONTEXT_FALLBACK, false, List.of());
        }

        String candidateJson = extractJsonObject(metadataJson);
        if (candidateJson != null) {
            try {
                StreamingMetadataPayload payload = objectMapper.readValue(candidateJson, StreamingMetadataPayload.class);
                boolean sufficient = Boolean.TRUE.equals(payload.sufficientContext());
                if (!sufficient) {
                    return new ResolvedAnswer(
                            safeAnswer.isBlank() ? INSUFFICIENT_CONTEXT_FALLBACK : safeAnswer,
                            false,
                            List.of());
                }
                List<Citation> citations = resolveCitedIds(payload.citedChunkIds(), chunksById);
                if (safeAnswer.isBlank()) {
                    return new ResolvedAnswer(INSUFFICIENT_CONTEXT_FALLBACK, false, List.of());
                }
                return new ResolvedAnswer(safeAnswer, true, citations);
            } catch (JsonProcessingException ignored) {
                // Fall back safely with no fabricated citations.
            }
        }

        if (safeAnswer.isBlank()) {
            return new ResolvedAnswer(INSUFFICIENT_CONTEXT_FALLBACK, false, List.of());
        }
        return new ResolvedAnswer(safeAnswer, false, List.of());
    }

    private Map<UUID, RetrievedChunk> indexChunks(List<RetrievedChunk> retrievedChunks) {
        Map<UUID, RetrievedChunk> chunksById = new LinkedHashMap<>();
        if (retrievedChunks != null) {
            for (RetrievedChunk chunk : retrievedChunks) {
                chunksById.put(chunk.chunkId(), chunk);
            }
        }
        return chunksById;
    }

    private List<Citation> resolveCitedIds(List<String> citedChunkIds,
                                           Map<UUID, RetrievedChunk> chunksById) {
        if (citedChunkIds == null || citedChunkIds.isEmpty()) {
            return List.of();
        }
        Set<UUID> seen = new LinkedHashSet<>();
        List<Citation> resolved = new ArrayList<>();
        for (String rawId : citedChunkIds) {
            if (rawId == null || rawId.isBlank()) {
                continue;
            }
            UUID parsed;
            try {
                parsed = UUID.fromString(rawId.trim());
            } catch (IllegalArgumentException ex) {
                continue;
            }
            RetrievedChunk chunk = chunksById.get(parsed);
            if (chunk != null && seen.add(parsed)) {
                resolved.add(new Citation(
                        chunk.chunkId(),
                        chunk.filePath(),
                        chunk.startLine(),
                        chunk.endLine(),
                        chunk.commitSha()));
            }
        }
        return List.copyOf(resolved);
    }

    private String extractJsonObject(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        int firstBrace = trimmed.indexOf('{');
        int lastBrace = trimmed.lastIndexOf('}');
        if (firstBrace < 0 || lastBrace <= firstBrace) {
            return null;
        }
        return trimmed.substring(firstBrace, lastBrace + 1);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ModelRagPayload(
            String answer,
            Boolean sufficientContext,
            List<String> citedChunkIds
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record StreamingMetadataPayload(
            Boolean sufficientContext,
            List<String> citedChunkIds
    ) {
    }

    public record ResolvedAnswer(
            String answer,
            boolean sufficientContext,
            List<Citation> citations
    ) {
    }
}
