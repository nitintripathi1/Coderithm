package com.coderithm.app.agent.repository;

import com.coderithm.app.agent.domain.ToolAuditLog;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ToolAuditLogRepository extends JpaRepository<ToolAuditLog, UUID> {

    List<ToolAuditLog> findByUserIdOrderByCreatedAtDesc(UUID userId);

    List<ToolAuditLog> findByUserIdAndRepoIdOrderByCreatedAtDesc(UUID userId, UUID repoId);
}
