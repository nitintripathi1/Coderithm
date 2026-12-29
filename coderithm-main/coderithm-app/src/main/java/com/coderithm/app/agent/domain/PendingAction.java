package com.coderithm.app.agent.domain;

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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "pending_actions")
public class PendingAction {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "repo_id", nullable = false, updatable = false)
    private UUID repoId;

    @Column(name = "conversation_id", updatable = false)
    private UUID conversationId;

    @Column(name = "tool_name", nullable = false, length = 100, updatable = false)
    private String toolName;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "arguments_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> arguments = new LinkedHashMap<>();

    @Column(nullable = false, columnDefinition = "TEXT")
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PendingActionStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result_json", columnDefinition = "jsonb")
    private Map<String, Object> result;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "executed_at")
    private Instant executedAt;

    protected PendingAction() {
    }

    public PendingAction(UUID userId,
                         UUID repoId,
                         UUID conversationId,
                         String toolName,
                         Map<String, Object> arguments,
                         String reason) {
        this.userId = userId;
        this.repoId = repoId;
        this.conversationId = conversationId;
        this.toolName = toolName;
        this.arguments = arguments != null ? new LinkedHashMap<>(arguments) : new LinkedHashMap<>();
        this.reason = reason;
        this.status = PendingActionStatus.PENDING;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
        if (this.status == null) {
            this.status = PendingActionStatus.PENDING;
        }
        if (this.arguments == null) {
            this.arguments = new LinkedHashMap<>();
        }
    }

    public void markConfirmed(Instant now) {
        this.status = PendingActionStatus.CONFIRMED;
        this.reviewedAt = now;
    }

    public void markExecuted(Map<String, Object> resultMap, Instant now) {
        this.status = PendingActionStatus.EXECUTED;
        this.result = resultMap != null ? new LinkedHashMap<>(resultMap) : new LinkedHashMap<>();
        this.executedAt = now;
    }

    public void markFailed(String errorMessage, Instant now) {
        this.status = PendingActionStatus.FAILED;
        this.errorMessage = errorMessage;
        this.executedAt = now;
    }

    public void markRejected(Instant now) {
        this.status = PendingActionStatus.REJECTED;
        this.reviewedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getRepoId() {
        return repoId;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public String getToolName() {
        return toolName;
    }

    public Map<String, Object> getArguments() {
        return arguments == null ? Map.of() : Map.copyOf(arguments);
    }

    public String getReason() {
        return reason;
    }

    public PendingActionStatus getStatus() {
        return status;
    }

    public Map<String, Object> getResult() {
        return result == null ? null : Map.copyOf(result);
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getReviewedAt() {
        return reviewedAt;
    }

    public Instant getExecutedAt() {
        return executedAt;
    }
}
