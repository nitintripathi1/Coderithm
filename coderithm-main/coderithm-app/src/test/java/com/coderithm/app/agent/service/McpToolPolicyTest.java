package com.coderithm.app.agent.service;

import com.coderithm.app.common.exception.BadRequestException;
import com.coderithm.app.common.exception.ForbiddenException;
import com.coderithm.app.repo.domain.RepositoryEntity;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class McpToolPolicyTest {

    private final McpToolPolicy policy = new McpToolPolicy();

    @Test
    void validatesAllowListReadWriteClassificationAndRepoOwnershipScoping() {
        UUID userId = UUID.randomUUID();
        UUID repoId = UUID.randomUUID();
        RepositoryEntity repo = new RepositoryEntity(
                userId, "acme/demo", "https://github.com/acme/demo", "main", null);
        ReflectionTestUtils.setField(repo, "id", repoId);

        assertThat(policy.isReadTool("list_open_prs")).isTrue();
        assertThat(policy.isReadTool("run_readonly_sql")).isTrue();
        assertThat(policy.isWriteTool("create_issue")).isTrue();
        assertThat(policy.isReadTool("create_issue")).isFalse();

        assertThatThrownBy(() -> policy.assertToolAllowed("delete_repo"))
                .isInstanceOf(BadRequestException.class);

        Map<String, Object> statsArgs = policy.validateAndScopeArguments("repo_stats", Map.of(), repo);
        assertThat(statsArgs).containsEntry("repoId", repoId.toString());

        UUID foreignRepoId = UUID.randomUUID();
        assertThatThrownBy(() -> policy.validateAndScopeArguments(
                "repo_stats", Map.of("repoId", foreignRepoId.toString()), repo))
                .isInstanceOf(ForbiddenException.class);

        assertThatThrownBy(() -> policy.validateAndScopeArguments(
                "list_open_prs", Map.of("repo", "other-org/secret"), repo))
                .isInstanceOf(ForbiddenException.class);

        assertThatThrownBy(() -> policy.validateAndScopeArguments(
                "run_readonly_sql", Map.of("query", "SELECT email FROM users"), repo))
                .isInstanceOf(BadRequestException.class);

        assertThatThrownBy(() -> policy.validateAndScopeArguments(
                "run_readonly_sql", Map.of("query", "DELETE FROM repos"), repo))
                .isInstanceOf(BadRequestException.class);

        Map<String, Object> validSql = policy.validateAndScopeArguments(
                "run_readonly_sql", Map.of("query", "SELECT id, name FROM repos"), repo);
        assertThat(validSql).containsEntry("query", "SELECT id, name FROM repos");
    }
}
