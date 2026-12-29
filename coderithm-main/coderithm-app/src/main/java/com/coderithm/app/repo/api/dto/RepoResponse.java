package com.coderithm.app.repo.api.dto;

import com.coderithm.app.repo.domain.RepoStatus;
import com.coderithm.app.repo.domain.RepositoryEntity;

import java.time.Instant;
import java.util.UUID;

public record RepoResponse(
        UUID id,
        UUID ownerId,
        String name,
        String githubUrl,
        String defaultBranch,
        String description,
        RepoStatus status,
        Instant createdAt,
        Instant updatedAt
) {
    public static RepoResponse from(RepositoryEntity entity) {
        return new RepoResponse(
                entity.getId(),
                entity.getOwnerId(),
                entity.getName(),
                entity.getGithubUrl(),
                entity.getDefaultBranch(),
                entity.getDescription(),
                entity.getStatus(),
                entity.getCreatedAt(),
                entity.getUpdatedAt()
        );
    }
}
