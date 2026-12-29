package com.coderithm.app.repo.api;

import com.coderithm.app.common.security.AuthenticatedUser;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.service.RepoService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/repos")
public class RepositoryController {

    private final RepoService repoService;

    public RepositoryController(RepoService repoService) {
        this.repoService = repoService;
    }

    @PostMapping
    public ResponseEntity<RepoResponse> createRepo(@AuthenticationPrincipal AuthenticatedUser currentUser,
                                                   @Valid @RequestBody CreateRepoRequest request) {
        RepoResponse created = repoService.createRepo(currentUser.userId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping
    public ResponseEntity<List<RepoResponse>> listRepos(@AuthenticationPrincipal AuthenticatedUser currentUser) {
        return ResponseEntity.ok(repoService.listRepos(currentUser.userId()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<RepoResponse> getRepo(@AuthenticationPrincipal AuthenticatedUser currentUser,
                                                @PathVariable UUID id) {
        return ResponseEntity.ok(repoService.getRepo(id, currentUser.userId()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteRepo(@AuthenticationPrincipal AuthenticatedUser currentUser,
                                           @PathVariable UUID id) {
        repoService.deleteRepo(id, currentUser.userId());
        return ResponseEntity.noContent().build();
    }
}
