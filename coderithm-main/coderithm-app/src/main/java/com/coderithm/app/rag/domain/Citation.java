package com.coderithm.app.rag.domain;

import java.util.UUID;

public record Citation(
        UUID chunkId,
        String filePath,
        int startLine,
        int endLine,
        String commitSha
) {
}
