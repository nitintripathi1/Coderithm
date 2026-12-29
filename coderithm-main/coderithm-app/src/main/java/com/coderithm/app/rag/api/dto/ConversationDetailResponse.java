package com.coderithm.app.rag.api.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ConversationDetailResponse(
        UUID id,
        UUID repoId,
        String title,
        Instant createdAt,
        Instant updatedAt,
        List<ChatMessageResponse> messages
) {
}
