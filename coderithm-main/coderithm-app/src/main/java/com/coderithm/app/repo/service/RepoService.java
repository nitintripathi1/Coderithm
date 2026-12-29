package com.coderithm.app.repo.service;

import com.coderithm.app.common.event.RepositoryCacheInvalidationEvent;
import com.coderithm.app.common.exception.ConflictException;
import com.coderithm.app.common.exception.ForbiddenException;
import com.coderithm.app.common.exception.ResourceNotFoundException;
import com.coderithm.app.ingestion.service.GitUrlValidator;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.domain.RepositoryEntity;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class RepoService {

    private static final String GITHUB_HTTPS_PREFIX = "https://github.com/";
    private static final String DEFAULT_BRANCH = "main";

    private final RepoJpaRepository repoJpaRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final GitUrlValidator gitUrlValidator;

    public RepoService(RepoJpaRepository repoJpaRepository) {
        this(repoJpaRepository, event -> {
        }, new GitUrlValidator());
    }

    public RepoService(RepoJpaRepository repoJpaRepository, ApplicationEventPublisher eventPublisher) {
        this(repoJpaRepository, eventPublisher, new GitUrlValidator());
    }

    @Autowired
    public RepoService(RepoJpaRepository repoJpaRepository,
                       ApplicationEventPublisher eventPublisher,
                       GitUrlValidator gitUrlValidator) {
        this.repoJpaRepository = repoJpaRepository;
        this.eventPublisher = eventPublisher;
        this.gitUrlValidator = gitUrlValidator;
    }

    @Transactional
    public RepoResponse createRepo(UUID ownerId, CreateRepoRequest request) {
        String normalizedUrl = gitUrlValidator.validatePublicGithubUrl(request.githubUrl());
        if (repoJpaRepository.existsByOwnerIdAndGithubUrl(ownerId, normalizedUrl)) {
            throw new ConflictException("Repository is already registered");
        }

        String name = (request.name() != null && !request.name().isBlank())
                ? request.name().trim()
                : extractNameFromUrl(normalizedUrl);
        String branch = (request.defaultBranch() != null && !request.defaultBranch().isBlank())
                ? gitUrlValidator.validateBranchName(request.defaultBranch())
                : DEFAULT_BRANCH;
        String description = (request.description() != null && !request.description().isBlank())
                ? request.description().trim()
                : null;

        RepositoryEntity entity = new RepositoryEntity(ownerId, name, normalizedUrl, branch, description);
        RepositoryEntity saved = repoJpaRepository.save(entity);
        return RepoResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public List<RepoResponse> listRepos(UUID ownerId) {
        return repoJpaRepository.findAllByOwnerIdOrderByCreatedAtDesc(ownerId)
                .stream()
                .map(RepoResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public RepoResponse getRepo(UUID repoId, UUID currentUserId) {
        RepositoryEntity repo = findOwnedRepoOrThrow(repoId, currentUserId);
        return RepoResponse.from(repo);
    }

    @Transactional
    public void deleteRepo(UUID repoId, UUID currentUserId) {
        RepositoryEntity repo = findOwnedRepoOrThrow(repoId, currentUserId);
        repoJpaRepository.delete(repo);
        eventPublisher.publishEvent(new RepositoryCacheInvalidationEvent(
                repoId,
                RepositoryCacheInvalidationEvent.Reason.DELETED));
    }

    @Transactional(readOnly = true)
    public RepositoryEntity getOwnedRepoEntity(UUID repoId, UUID currentUserId) {
        return findOwnedRepoOrThrow(repoId, currentUserId);
    }

    @Transactional
    public void updateStatus(UUID repoId, com.coderithm.app.repo.domain.RepoStatus status) {
        RepositoryEntity repo = repoJpaRepository.findById(repoId)
                .orElseThrow(() -> new ResourceNotFoundException("Repository not found"));
        repo.markStatus(status);
        repoJpaRepository.save(repo);
    }

    private RepositoryEntity findOwnedRepoOrThrow(UUID repoId, UUID currentUserId) {
        RepositoryEntity repo = repoJpaRepository.findById(repoId)
                .orElseThrow(() -> new ResourceNotFoundException("Repository not found"));

        if (!repo.getOwnerId().equals(currentUserId)) {
            throw new ForbiddenException("You do not have permission to access this repository");
        }
        return repo;
    }

    private String normalizeGithubUrl(String rawUrl) {
        String url = rawUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (url.endsWith(".git")) {
            url = url.substring(0, url.length() - 4);
        }
        return url;
    }

    private String extractNameFromUrl(String normalizedUrl) {
        if (normalizedUrl.startsWith(GITHUB_HTTPS_PREFIX)) {
            return normalizedUrl.substring(GITHUB_HTTPS_PREFIX.length());
        }
        return normalizedUrl;
    }
}
