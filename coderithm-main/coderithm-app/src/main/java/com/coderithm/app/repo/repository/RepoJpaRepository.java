package com.coderithm.app.repo.repository;

import com.coderithm.app.repo.domain.RepositoryEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface RepoJpaRepository extends JpaRepository<RepositoryEntity, UUID> {

    List<RepositoryEntity> findAllByOwnerIdOrderByCreatedAtDesc(UUID ownerId);

    boolean existsByOwnerIdAndGithubUrl(UUID ownerId, String githubUrl);
}
