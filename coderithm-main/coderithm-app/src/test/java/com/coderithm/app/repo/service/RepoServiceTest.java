package com.coderithm.app.repo.service;

import com.coderithm.app.common.exception.ConflictException;
import com.coderithm.app.common.exception.ForbiddenException;
import com.coderithm.app.common.exception.ResourceNotFoundException;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.domain.RepoStatus;
import com.coderithm.app.repo.domain.RepositoryEntity;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RepoServiceTest {

    @Mock
    private RepoJpaRepository repoJpaRepository;

    private RepoService repoService;

    @BeforeEach
    void setUp() {
        repoService = new RepoService(repoJpaRepository);
    }

    @Test
    void createRepoNormalizesUrlAndDerivesDefaults() {
        UUID ownerId = UUID.randomUUID();
        when(repoJpaRepository.existsByOwnerIdAndGithubUrl(ownerId, "https://github.com/octocat/hello-world"))
                .thenReturn(false);
        when(repoJpaRepository.save(any(RepositoryEntity.class))).thenAnswer(inv -> {
            RepositoryEntity entity = inv.getArgument(0);
            ReflectionTestUtils.setField(entity, "id", UUID.randomUUID());
            return entity;
        });

        RepoResponse response = repoService.createRepo(ownerId, new CreateRepoRequest(
                "https://github.com/octocat/hello-world.git/",
                null,
                null,
                "  Sample repo  "));

        assertThat(response.githubUrl()).isEqualTo("https://github.com/octocat/hello-world");
        assertThat(response.name()).isEqualTo("octocat/hello-world");
        assertThat(response.defaultBranch()).isEqualTo("main");
        assertThat(response.description()).isEqualTo("Sample repo");
        assertThat(response.status()).isEqualTo(RepoStatus.PENDING);
    }

    @Test
    void createRepoThrowsConflictWhenDuplicateForOwner() {
        UUID ownerId = UUID.randomUUID();
        when(repoJpaRepository.existsByOwnerIdAndGithubUrl(ownerId, "https://github.com/octocat/hello-world"))
                .thenReturn(true);

        assertThatThrownBy(() -> repoService.createRepo(ownerId, new CreateRepoRequest(
                "https://github.com/octocat/hello-world", null, null, null)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void getRepoThrowsForbiddenForDifferentOwner() {
        UUID ownerId = UUID.randomUUID();
        UUID otherUserId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();

        RepositoryEntity entity = new RepositoryEntity(
                ownerId, "octocat/hello-world", "https://github.com/octocat/hello-world", "main", null);
        ReflectionTestUtils.setField(entity, "id", repoId);
        when(repoJpaRepository.findById(repoId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> repoService.getRepo(repoId, otherUserId))
                .isInstanceOf(ForbiddenException.class);
    }

    @Test
    void deleteRepoThrowsForbiddenForDifferentOwnerWithoutDeleting() {
        UUID ownerId = UUID.randomUUID();
        UUID otherUserId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();

        RepositoryEntity entity = new RepositoryEntity(
                ownerId, "octocat/hello-world", "https://github.com/octocat/hello-world", "main", null);
        ReflectionTestUtils.setField(entity, "id", repoId);
        when(repoJpaRepository.findById(repoId)).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> repoService.deleteRepo(repoId, otherUserId))
                .isInstanceOf(ForbiddenException.class);

        verify(repoJpaRepository, never()).delete(any());
    }

    @Test
    void getRepoThrowsNotFoundWhenMissing() {
        UUID repoId = UUID.randomUUID();
        when(repoJpaRepository.findById(repoId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> repoService.getRepo(repoId, UUID.randomUUID()))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
