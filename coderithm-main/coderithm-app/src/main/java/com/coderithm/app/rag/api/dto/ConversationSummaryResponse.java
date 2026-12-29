package com.coderithm.app.rag.api.dto;

import com.coderithm.app.rag.domain.ChatConversation;

import java.time.Instant;
import java.util.UUID;

public record ConversationSummaryResponse(
        UUID id,
        UUID repoId,
        String title,
        Instant createdAt,
        Instant updatedAt
) {
    public static ConversationSummaryResponse from(ChatConversation conversation) {
        return new ConversationSummaryResponse(
                conversation.getId(),
                conversation.getRepoId(),
                conversation.getTitle(),
                conversation.getCreatedAt(),
                conversation.getUpdatedAt()
        );
    }
}
