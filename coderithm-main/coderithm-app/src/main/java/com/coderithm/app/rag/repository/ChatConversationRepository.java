package com.coderithm.app.rag.repository;

import com.coderithm.app.rag.domain.ChatConversation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChatConversationRepository extends JpaRepository<ChatConversation, UUID> {

    List<ChatConversation> findByUserIdAndRepoIdOrderByUpdatedAtDesc(UUID userId, UUID repoId);

    Optional<ChatConversation> findByIdAndRepoIdAndUserId(UUID id, UUID repoId, UUID userId);
}
