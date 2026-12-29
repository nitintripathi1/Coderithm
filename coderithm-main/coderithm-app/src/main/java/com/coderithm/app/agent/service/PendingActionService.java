package com.coderithm.app.agent.service;

import com.coderithm.app.agent.api.dto.PendingActionResponse;
import com.coderithm.app.agent.domain.PendingAction;
import com.coderithm.app.agent.domain.PendingActionStatus;
import com.coderithm.app.agent.domain.ToolAuditActionType;
import com.coderithm.app.agent.domain.ToolAuditOutcome;
import com.coderithm.app.agent.repository.PendingActionRepository;
import com.coderithm.app.common.exception.ConflictException;
import com.coderithm.app.common.exception.ForbiddenException;
import com.coderithm.app.common.exception.ResourceNotFoundException;
import com.coderithm.app.observability.CoderithmMetrics;
import com.coderithm.app.repo.domain.RepositoryEntity;
import com.coderithm.app.repo.service.RepoService;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class PendingActionService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final PendingActionRepository pendingActionRepository;
    private final RepoService repoService;
    private final McpToolPolicy toolPolicy;
    private final McpClientService mcpClientService;
    private final ToolAuditService auditService;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;
    private final CoderithmMetrics metrics;

    public PendingActionService(PendingActionRepository pendingActionRepository,
            RepoService repoService,
            McpToolPolicy toolPolicy,
            McpClientService mcpClientService,
            ToolAuditService auditService,
            ObjectMapper objectMapper,
            TransactionTemplate transactionTemplate,
            CoderithmMetrics metrics) {
        this.pendingActionRepository = pendingActionRepository;
        this.repoService = repoService;
        this.toolPolicy = toolPolicy;
        this.mcpClientService = mcpClientService;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.transactionTemplate = transactionTemplate;
        this.metrics = metrics;
    }

    @Transactional
    public PendingAction createPendingAction(UUID userId,
            RepositoryEntity ownedRepo,
            UUID conversationId,
            String toolName,
            Map<String, Object> rawArguments,
            String reason) {
        if (!toolPolicy.isWriteTool(toolName)) {
            throw new IllegalArgumentException("Only guarded write tools require pending actions: " + toolName);
        }
        Map<String, Object> scopedArgs = toolPolicy.validateAndScopeArguments(toolName, rawArguments, ownedRepo);
        String safeReason = (reason != null && !reason.isBlank())
                ? reason.trim()
                : "Agent proposed write operation '" + toolName + "' awaiting human approval";

        PendingAction pending = new PendingAction(
                userId,
                ownedRepo.getId(),
                conversationId,
                toolName,
                scopedArgs,
                safeReason);
        return pendingActionRepository.save(pending);
    }

    @Transactional(readOnly = true)
    public List<PendingActionResponse> listActions(UUID userId, UUID repoId) {
        if (repoId != null) {
            repoService.getOwnedRepoEntity(repoId, userId);
            return pendingActionRepository.findByUserIdAndRepoIdOrderByCreatedAtDesc(userId, repoId)
                    .stream()
                    .map(PendingActionResponse::from)
                    .toList();
        }
        return pendingActionRepository.findByUserIdOrderByCreatedAtDesc(userId)
                .stream()
                .map(PendingActionResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public PendingActionResponse getAction(UUID actionId, UUID userId) {
        PendingAction action = findOwnedActionOrThrow(actionId, userId);
        return PendingActionResponse.from(action);
    }

    public PendingActionResponse confirmAction(UUID actionId, UUID userId) {
        PreparedExecution prepared = transactionTemplate.execute(status -> {
            PendingAction action = findOwnedActionOrThrow(actionId, userId);
            if (action.getStatus() != PendingActionStatus.PENDING) {
                throw new ConflictException(
                        "Pending action cannot be confirmed because current status is " + action.getStatus());
            }
            RepositoryEntity ownedRepo = repoService.getOwnedRepoEntity(action.getRepoId(), userId);
            Map<String, Object> validatedArgs = toolPolicy.validateAndScopeArguments(
                    action.getToolName(), action.getArguments(), ownedRepo);

            action.markConfirmed(Instant.now());
            pendingActionRepository.save(action);
            return new PreparedExecution(action.getId(), ownedRepo.getId(), action.getToolName(), validatedArgs);
        });

        long startNanos = System.nanoTime();
        try {
            String rawOutput = mcpClientService.executeToolDirect(prepared.toolName(), prepared.validatedArgs());
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            Map<String, Object> parsedResult = parseResultMap(rawOutput);

            PendingAction updated = transactionTemplate.execute(status -> {
                PendingAction action = findOwnedActionOrThrow(prepared.actionId(), userId);
                action.markExecuted(parsedResult, Instant.now());
                return pendingActionRepository.save(action);
            });
            auditService.record(
                    userId,
                    prepared.repoId(),
                    prepared.actionId(),
                    prepared.toolName(),
                    ToolAuditActionType.WRITE,
                    prepared.validatedArgs(),
                    ToolAuditOutcome.SUCCESS,
                    rawOutput,
                    null,
                    durationMs);
            metrics.recordMcpToolExecution(prepared.toolName(), "write", "success", System.nanoTime() - startNanos);
            return PendingActionResponse.from(updated);
        } catch (Exception ex) {
            long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
            String errorMsg = ex.getMessage() != null ? ex.getMessage() : "MCP tool execution failed";
            transactionTemplate.executeWithoutResult(status -> {
                PendingAction action = findOwnedActionOrThrow(prepared.actionId(), userId);
                action.markFailed(errorMsg, Instant.now());
                pendingActionRepository.save(action);
            });
            auditService.record(
                    userId,
                    prepared.repoId(),
                    prepared.actionId(),
                    prepared.toolName(),
                    ToolAuditActionType.WRITE,
                    prepared.validatedArgs(),
                    ToolAuditOutcome.FAILED,
                    null,
                    errorMsg,
                    durationMs);
            metrics.recordMcpToolExecution(prepared.toolName(), "write", "failed", System.nanoTime() - startNanos);
            if (ex instanceof McpIntegrationException mcpEx) {
                throw mcpEx;
            }
            throw new McpIntegrationException("Confirmed action execution failed: " + errorMsg, ex);
        }
    }

    @Transactional
    public PendingActionResponse rejectAction(UUID actionId, UUID userId, String reason) {
        PendingAction action = findOwnedActionOrThrow(actionId, userId);
        repoService.getOwnedRepoEntity(action.getRepoId(), userId);

        if (action.getStatus() != PendingActionStatus.PENDING) {
            throw new ConflictException(
                    "Pending action cannot be rejected because current status is " + action.getStatus());
        }
        action.markRejected(Instant.now());
        PendingAction saved = pendingActionRepository.save(action);

        String rejectSummary = (reason != null && !reason.isBlank())
                ? "Rejected by user: " + reason.trim()
                : "Rejected by user";
        auditService.record(
                userId,
                saved.getRepoId(),
                saved.getId(),
                saved.getToolName(),
                ToolAuditActionType.REJECTED,
                saved.getArguments(),
                ToolAuditOutcome.REJECTED,
                rejectSummary,
                null,
                0L);
        metrics.recordMcpToolExecution(saved.getToolName(), "rejected", "rejected", 0L);
        return PendingActionResponse.from(saved);
    }

    private PendingAction findOwnedActionOrThrow(UUID actionId, UUID userId) {
        PendingAction action = pendingActionRepository.findById(actionId)
                .orElseThrow(() -> new ResourceNotFoundException("Pending action not found: " + actionId));
        if (!action.getUserId().equals(userId)) {
            throw new ForbiddenException("You do not have permission to access this pending action");
        }
        return action;
    }

    private Map<String, Object> parseResultMap(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(rawOutput, MAP_TYPE);
        } catch (Exception ex) {
            return Map.of("output", rawOutput);
        }
    }

    private record PreparedExecution(
            UUID actionId,
            UUID repoId,
            String toolName,
            Map<String, Object> validatedArgs) {
    }

    
}
