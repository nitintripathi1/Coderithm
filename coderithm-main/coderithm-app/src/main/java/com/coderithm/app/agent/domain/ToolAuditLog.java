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
@Table(name = "tool_audit_logs")
public class ToolAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "repo_id", nullable = false, updatable = false)
    private UUID repoId;

    @Column(name = "pending_action_id", updatable = false)
    private UUID pendingActionId;

    @Column(name = "tool_name", nullable = false, length = 100, updatable = false)
    private String toolName;

    @Enumerated(EnumType.STRING)
    @Column(name = "action_type", nullable = false, length = 20, updatable = false)
    private ToolAuditActionType actionType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "arguments_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> arguments = new LinkedHashMap<>();

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20, updatable = false)
    private ToolAuditOutcome outcome;

    @Column(name = "result_summary", columnDefinition = "TEXT")
    private String resultSummary;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "duration_ms", nullable = false)
    private long durationMs;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ToolAuditLog() {
    }

    public ToolAuditLog(UUID userId,
                        UUID repoId,
                        UUID pendingActionId,
                        String toolName,
                        ToolAuditActionType actionType,
                        Map<String, Object> arguments,
                        ToolAuditOutcome outcome,
                        String resultSummary,
                        String errorMessage,
                        long durationMs) {
        this.userId = userId;
        this.repoId = repoId;
        this.pendingActionId = pendingActionId;
        this.toolName = toolName;
        this.actionType = actionType;
        this.arguments = arguments != null ? new LinkedHashMap<>(arguments) : new LinkedHashMap<>();
        this.outcome = outcome;
        this.resultSummary = resultSummary;
        this.errorMessage = errorMessage;
        this.durationMs = Math.max(0L, durationMs);
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
        if (this.arguments == null) {
            this.arguments = new LinkedHashMap<>();
        }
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

    public UUID getPendingActionId() {
        return pendingActionId;
    }

    public String getToolName() {
        return toolName;
    }

    public ToolAuditActionType getActionType() {
        return actionType;
    }

    public Map<String, Object> getArguments() {
        return arguments == null ? Map.of() : Map.copyOf(arguments);
    }

    public ToolAuditOutcome getOutcome() {
        return outcome;
    }

    public String getResultSummary() {
        return resultSummary;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
