package com.coderithm.app.rag.api.dto;

import com.coderithm.app.rag.domain.ChatMessage;
import com.coderithm.app.rag.domain.ChatMessageRole;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ChatMessageResponse(
        UUID id,
        ChatMessageRole role,
        String content,
        List<CitationResponse> citations,
        Instant createdAt
) {
    public static ChatMessageResponse from(ChatMessage message) {
        return new ChatMessageResponse(
                message.getId(),
                message.getRole(),
                message.getContent(),
                message.getCitations().stream()
                        .map(CitationResponse::from)
                        .toList(),
                message.getCreatedAt()
        );
    }
}
