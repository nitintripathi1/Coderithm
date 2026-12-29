package com.coderithm.app.ingestion.service;

import com.coderithm.app.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GitUrlValidatorTest {

    private final GitUrlValidator validator = new GitUrlValidator();

    @Test
    void acceptsValidPublicGithubHttpsUrlsAndNormalizes() {
        assertThat(validator.validatePublicGithubUrl("https://github.com/spring-projects/spring-boot"))
                .isEqualTo("https://github.com/spring-projects/spring-boot");
        assertThat(validator.validatePublicGithubUrl("https://github.com/octocat/Hello-World.git/"))
                .isEqualTo("https://github.com/octocat/Hello-World");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "http://github.com/owner/repo",
            "file:///etc/passwd",
            "ssh://git@github.com/owner/repo.git",
            "https://user:pass@github.com/owner/repo",
            "https://169.254.169.254/latest/meta-data",
            "https://127.0.0.1/owner/repo",
            "https://localhost/owner/repo",
            "https://evil.com/github.com/owner/repo",
            "https://github.com:8443/owner/repo",
            "https://github.com/owner/repo?token=secret",
            "https://github.com/owner/repo#frag",
            "https://github.com/owner",
            "https://github.com/owner/repo/extra",
            "https://github.com/../repo"
    })
    void rejectsUnsafeOrInvalidUrls(String unsafeUrl) {
        assertThatThrownBy(() -> validator.validatePublicGithubUrl(unsafeUrl))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void validatesBranchNamesSafely() {
        assertThat(validator.validateBranchName("main")).isEqualTo("main");
        assertThat(validator.validateBranchName("feature/phase-2_test")).isEqualTo("feature/phase-2_test");

        assertThatThrownBy(() -> validator.validateBranchName("-u/evil")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> validator.validateBranchName("main..dev")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> validator.validateBranchName("")).isInstanceOf(BadRequestException.class);
    }
}
