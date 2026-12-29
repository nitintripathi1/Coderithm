package com.coderithm.app.rag.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "messages")
public class ChatMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private ChatMessageRole role;

    @Column(nullable = false, columnDefinition = "TEXT", updatable = false)
    private String content;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "citations_json", nullable = false, columnDefinition = "jsonb")
    private List<Citation> citations = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ChatMessage() {
    }

    public ChatMessage(UUID conversationId,
                       ChatMessageRole role,
                       String content,
                       List<Citation> citations) {
        this.conversationId = conversationId;
        this.role = role;
        this.content = content;
        this.citations = citations != null ? new ArrayList<>(citations) : new ArrayList<>();
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
        if (this.citations == null) {
            this.citations = new ArrayList<>();
        }
    }

    public UUID getId() {
        return id;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public ChatMessageRole getRole() {
        return role;
    }

    public String getContent() {
        return content;
    }

    public List<Citation> getCitations() {
        return citations == null ? List.of() : List.copyOf(citations);
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
