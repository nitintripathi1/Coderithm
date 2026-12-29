package com.coderithm.app.repo;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.common.exception.ApiErrorResponse;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.api.dto.RepoResponse;
import com.coderithm.app.repo.domain.RepoStatus;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RepoIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private RepoJpaRepository repoJpaRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private UserRepository userRepository;

    @BeforeEach
    void cleanDatabase() {
        repoJpaRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void authenticatedUserCanCreateListGetAndDeleteOwnedRepositories() {
        AuthResponse user = registerUser("owner@coderithm.io", "Owner User");
        HttpHeaders headers = bearerHeaders(user.accessToken());

        CreateRepoRequest createReq = new CreateRepoRequest(
                "https://github.com/spring-projects/spring-boot.git",
                null,
                "main",
                "Spring Boot core");

        ResponseEntity<RepoResponse> createResp = restTemplate.exchange(
                "/api/repos",
                HttpMethod.POST,
                new HttpEntity<>(createReq, headers),
                RepoResponse.class);

        assertThat(createResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        RepoResponse created = createResp.getBody();
        assertThat(created).isNotNull();
        assertThat(created.ownerId()).isEqualTo(user.user().id());
        assertThat(created.name()).isEqualTo("spring-projects/spring-boot");
        assertThat(created.githubUrl()).isEqualTo("https://github.com/spring-projects/spring-boot");
        assertThat(created.status()).isEqualTo(RepoStatus.PENDING);

        ResponseEntity<List<RepoResponse>> listResp = restTemplate.exchange(
                "/api/repos",
                HttpMethod.GET,
                new HttpEntity<>(headers),
                new ParameterizedTypeReference<>() {
                });
        assertThat(listResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listResp.getBody()).hasSize(1);
        assertThat(listResp.getBody().getFirst().id()).isEqualTo(created.id());

        ResponseEntity<RepoResponse> getResp = restTemplate.exchange(
                "/api/repos/" + created.id(),
                HttpMethod.GET,
                new HttpEntity<>(headers),
                RepoResponse.class);
        assertThat(getResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(getResp.getBody()).isNotNull();
        assertThat(getResp.getBody().id()).isEqualTo(created.id());

        ResponseEntity<Void> deleteResp = restTemplate.exchange(
                "/api/repos/" + created.id(),
                HttpMethod.DELETE,
                new HttpEntity<>(headers),
                Void.class);
        assertThat(deleteResp.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<ApiErrorResponse> afterDelete = restTemplate.exchange(
                "/api/repos/" + created.id(),
                HttpMethod.GET,
                new HttpEntity<>(headers),
                ApiErrorResponse.class);
        assertThat(afterDelete.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void enforcesRepositoryOwnershipAcrossUsers() {
        AuthResponse userA = registerUser("usera@coderithm.io", "User A");
        AuthResponse userB = registerUser("userb@coderithm.io", "User B");

        HttpHeaders headersA = bearerHeaders(userA.accessToken());
        HttpHeaders headersB = bearerHeaders(userB.accessToken());

        RepoResponse repoA = restTemplate.exchange(
                "/api/repos",
                HttpMethod.POST,
                new HttpEntity<>(new CreateRepoRequest(
                        "https://github.com/coderithm/private-repo", "private-repo", "main", null), headersA),
                RepoResponse.class).getBody();
        assertThat(repoA).isNotNull();

        // User B listing sees zero repos belonging to User A
        ResponseEntity<List<RepoResponse>> listB = restTemplate.exchange(
                "/api/repos",
                HttpMethod.GET,
                new HttpEntity<>(headersB),
                new ParameterizedTypeReference<>() {
                });
        assertThat(listB.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listB.getBody()).isEmpty();

        // User B cannot get User A's repo -> 403 Forbidden
        ResponseEntity<ApiErrorResponse> getForbidden = restTemplate.exchange(
                "/api/repos/" + repoA.id(),
                HttpMethod.GET,
                new HttpEntity<>(headersB),
                ApiErrorResponse.class);
        assertThat(getForbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // User B cannot delete User A's repo -> 403 Forbidden
        ResponseEntity<ApiErrorResponse> deleteForbidden = restTemplate.exchange(
                "/api/repos/" + repoA.id(),
                HttpMethod.DELETE,
                new HttpEntity<>(headersB),
                ApiErrorResponse.class);
        assertThat(deleteForbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Repo still exists for User A
        assertThat(repoJpaRepository.findById(repoA.id())).isPresent();
    }

    @Test
    void duplicateRepoRejectedForSameOwnerButAllowedForAnotherUser() {
        AuthResponse userA = registerUser("dupa@coderithm.io", "Dup A");
        AuthResponse userB = registerUser("dupb@coderithm.io", "Dup B");
        CreateRepoRequest req = new CreateRepoRequest(
                "https://github.com/octocat/Spoon-Knife", null, null, null);

        ResponseEntity<RepoResponse> firstA = restTemplate.exchange(
                "/api/repos", HttpMethod.POST, new HttpEntity<>(req, bearerHeaders(userA.accessToken())),
                RepoResponse.class);
        assertThat(firstA.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<ApiErrorResponse> duplicateA = restTemplate.exchange(
                "/api/repos", HttpMethod.POST, new HttpEntity<>(req, bearerHeaders(userA.accessToken())),
                ApiErrorResponse.class);
        assertThat(duplicateA.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        ResponseEntity<RepoResponse> firstB = restTemplate.exchange(
                "/api/repos", HttpMethod.POST, new HttpEntity<>(req, bearerHeaders(userB.accessToken())),
                RepoResponse.class);
        assertThat(firstB.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void getNonExistentRepoReturnsNotFound() {
        AuthResponse user = registerUser("notfound@coderithm.io", "NF User");
        ResponseEntity<ApiErrorResponse> response = restTemplate.exchange(
                "/api/repos/" + UUID.randomUUID(),
                HttpMethod.GET,
                new HttpEntity<>(bearerHeaders(user.accessToken())),
                ApiErrorResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private AuthResponse registerUser(String email, String fullName) {
        AuthResponse response = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest(email, "StrongPass123", fullName),
                AuthResponse.class).getBody();
        assertThat(response).isNotNull();
        return response;
    }

    private HttpHeaders bearerHeaders(String accessToken) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(accessToken);
        return headers;
    }
}
