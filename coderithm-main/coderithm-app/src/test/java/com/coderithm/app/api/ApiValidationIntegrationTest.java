package com.coderithm.app.api;

import com.coderithm.app.AbstractIntegrationTest;
import com.coderithm.app.auth.api.dto.AuthResponse;
import com.coderithm.app.auth.api.dto.LoginRequest;
import com.coderithm.app.auth.api.dto.RefreshTokenRequest;
import com.coderithm.app.auth.api.dto.RegisterRequest;
import com.coderithm.app.auth.repository.RefreshTokenRepository;
import com.coderithm.app.auth.repository.UserRepository;
import com.coderithm.app.common.exception.ApiErrorResponse;
import com.coderithm.app.common.security.AuthenticatedUser;
import com.coderithm.app.repo.api.dto.CreateRepoRequest;
import com.coderithm.app.repo.repository.RepoJpaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ApiValidationIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private RepoJpaRepository repoJpaRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private UserRepository userRepository;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        repoJpaRepository.deleteAll();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
    }

    @Test
    void registerValidatesFieldsAndReturnsFieldErrors() {
        RegisterRequest invalid = new RegisterRequest("not-an-email", "short", "");

        ResponseEntity<ApiErrorResponse> response = restTemplate.postForEntity(
                "/api/auth/register", invalid, ApiErrorResponse.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo(400);
        assertThat(response.getBody().fieldErrors())
                .extracting(ApiErrorResponse.FieldValidationError::field)
                .contains("email", "password", "fullName");
    }

    @Test
    void loginAndRefreshValidateRequiredFields() {
        ResponseEntity<ApiErrorResponse> loginResp = restTemplate.postForEntity(
                "/api/auth/login", new LoginRequest("invalid-email", ""), ApiErrorResponse.class);
        assertThat(loginResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(loginResp.getBody()).isNotNull();
        assertThat(loginResp.getBody().fieldErrors())
                .extracting(ApiErrorResponse.FieldValidationError::field)
                .contains("email", "password");

        ResponseEntity<ApiErrorResponse> refreshResp = restTemplate.postForEntity(
                "/api/auth/refresh", new RefreshTokenRequest("  "), ApiErrorResponse.class);
        assertThat(refreshResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(refreshResp.getBody()).isNotNull();
        assertThat(refreshResp.getBody().fieldErrors())
                .extracting(ApiErrorResponse.FieldValidationError::field)
                .contains("refreshToken");
    }

    @Test
    void createRepoRejectsInvalidGithubUrlAndMalformedUuid() {
        AuthResponse user = restTemplate.postForEntity(
                "/api/auth/register",
                new RegisterRequest("val@coderithm.io", "StrongPass123", "Validator"),
                AuthResponse.class).getBody();
        assertThat(user).isNotNull();

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(user.accessToken());

        CreateRepoRequest invalidUrlReq = new CreateRepoRequest(
                "http://gitlab.com/owner/repo", null, null, null);
        ResponseEntity<ApiErrorResponse> invalidUrlResp = restTemplate.exchange(
                "/api/repos", HttpMethod.POST, new HttpEntity<>(invalidUrlReq, headers), ApiErrorResponse.class);
        assertThat(invalidUrlResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(invalidUrlResp.getBody()).isNotNull();
        assertThat(invalidUrlResp.getBody().fieldErrors())
                .extracting(ApiErrorResponse.FieldValidationError::field)
                .contains("githubUrl");

        ResponseEntity<ApiErrorResponse> badUuidResp = restTemplate.exchange(
                "/api/repos/not-a-uuid", HttpMethod.GET, new HttpEntity<>(headers), ApiErrorResponse.class);
        assertThat(badUuidResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        HttpHeaders jsonHeaders = new HttpHeaders();
        jsonHeaders.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<ApiErrorResponse> badJsonResp = restTemplate.postForEntity(
                "/api/auth/login", new HttpEntity<>("{broken-json", jsonHeaders), ApiErrorResponse.class);
        assertThat(badJsonResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void roleBasedAuthorizationDeniesNonUserRoleOnReposEndpoint() throws Exception {
        var guestPrincipal = new AuthenticatedUser(UUID.randomUUID(), "guest@coderithm.io", "GUEST");
        var guestAuth = new UsernamePasswordAuthenticationToken(
                guestPrincipal, null, List.of(new SimpleGrantedAuthority("ROLE_GUEST")));

        mockMvc.perform(get("/api/repos").with(authentication(guestAuth)))
                .andExpect(status().isForbidden());

        var userPrincipal = new AuthenticatedUser(UUID.randomUUID(), "user@coderithm.io", "USER");
        var userAuth = new UsernamePasswordAuthenticationToken(
                userPrincipal, null, List.of(new SimpleGrantedAuthority("ROLE_USER")));

        mockMvc.perform(get("/api/repos").with(authentication(userAuth)))
                .andExpect(status().isOk());
    }
}
