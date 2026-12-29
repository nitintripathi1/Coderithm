package com.coderithm.app.rag.api.dto;

import com.coderithm.app.rag.domain.Citation;

import java.util.UUID;

public record CitationResponse(
        UUID chunkId,
        String filePath,
        int startLine,
        int endLine,
        String commitSha
) {
    public static CitationResponse from(Citation citation) {
        return new CitationResponse(
                citation.chunkId(),
                citation.filePath(),
                citation.startLine(),
                citation.endLine(),
                citation.commitSha()
        );
    }
}
