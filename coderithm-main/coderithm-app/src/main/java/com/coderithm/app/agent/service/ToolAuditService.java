package com.coderithm.app.agent.service;

import com.coderithm.app.agent.domain.ToolAuditActionType;
import com.coderithm.app.agent.domain.ToolAuditLog;
import com.coderithm.app.agent.domain.ToolAuditOutcome;
import com.coderithm.app.agent.repository.ToolAuditLogRepository;
import com.coderithm.app.common.security.SensitiveDataSanitizer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ToolAuditService {

    private static final int MAX_SUMMARY_LENGTH = 2000;

    private final ToolAuditLogRepository auditLogRepository;
    private final SensitiveDataSanitizer sanitizer;

    public ToolAuditService(ToolAuditLogRepository auditLogRepository) {
        this(auditLogRepository, new SensitiveDataSanitizer());
    }

    @Autowired
    public ToolAuditService(ToolAuditLogRepository auditLogRepository, SensitiveDataSanitizer sanitizer) {
        this.auditLogRepository = auditLogRepository;
        this.sanitizer = sanitizer;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ToolAuditLog record(UUID userId,
                               UUID repoId,
                               UUID pendingActionId,
                               String toolName,
                               ToolAuditActionType actionType,
                               Map<String, Object> arguments,
                               ToolAuditOutcome outcome,
                               String resultSummary,
                               String errorMessage,
                               long durationMs) {
        Map<String, Object> safeArgs = sanitizer.sanitizeArgumentMap(arguments);
        String safeSummary = truncate(sanitizer.sanitizeOutputText(resultSummary));
        String safeError = truncate(sanitizer.sanitizeErrorMessage(errorMessage));
        return auditLogRepository.save(new ToolAuditLog(
                userId,
                repoId,
                pendingActionId,
                toolName,
                actionType,
                safeArgs,
                outcome,
                safeSummary,
                safeError,
                durationMs));
    }

    @Transactional(readOnly = true)
    public List<ToolAuditLog> listAuditLogs(UUID userId, UUID repoId) {
        if (repoId != null) {
            return auditLogRepository.findByUserIdAndRepoIdOrderByCreatedAtDesc(userId, repoId);
        }
        return auditLogRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    private String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() <= MAX_SUMMARY_LENGTH ? text : text.substring(0, MAX_SUMMARY_LENGTH) + "...";
    }
}
