package com.coderithm.app.agent.repository;

import com.coderithm.app.agent.domain.PendingAction;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PendingActionRepository extends JpaRepository<PendingAction, UUID> {

    List<PendingAction> findByUserIdOrderByCreatedAtDesc(UUID userId);

    List<PendingAction> findByUserIdAndRepoIdOrderByCreatedAtDesc(UUID userId, UUID repoId);

    Optional<PendingAction> findByIdAndUserId(UUID id, UUID userId);
}
