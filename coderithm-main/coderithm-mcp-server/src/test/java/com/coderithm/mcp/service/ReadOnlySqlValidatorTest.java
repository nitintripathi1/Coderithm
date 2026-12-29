package com.coderithm.mcp.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReadOnlySqlValidatorTest {

    private final ReadOnlySqlValidator validator = new ReadOnlySqlValidator();

    @Test
    void acceptsValidSelectAndWithQueriesAndEnforcesLimit() {
        ReadOnlySqlValidator.ValidatedQuery q1 = validator.validateAndNormalize(
                "SELECT id, name FROM repos ORDER BY created_at DESC", 50);
        assertThat(q1.effectiveLimit()).isEqualTo(50);
        assertThat(q1.boundedSql()).contains("LIMIT 50");

        ReadOnlySqlValidator.ValidatedQuery q2 = validator.validateAndNormalize(
                "WITH counts AS (SELECT repo_id, count(*) AS c FROM code_chunks GROUP BY repo_id) SELECT * FROM counts LIMIT 10",
                50);
        assertThat(q2.effectiveLimit()).isEqualTo(10);

        ReadOnlySqlValidator.ValidatedQuery q3 = validator.validateAndNormalize(
                "SELECT id FROM repos LIMIT 999", 50);
        assertThat(q3.effectiveLimit()).isEqualTo(50);
    }

    @Test
    void rejectsWritesCommentsMultiStatementsAndSensitiveTables() {
        assertThatThrownBy(() -> validator.validateAndNormalize("DELETE FROM repos", 50))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.validateAndNormalize("SELECT id FROM repos; DROP TABLE repos", 50))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.validateAndNormalize("SELECT id FROM repos -- comment", 50))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.validateAndNormalize("SELECT pg_sleep(5)", 50))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.validateAndNormalize("SELECT email, password_hash FROM users", 50))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.validateAndNormalize("SELECT token_hash FROM refresh_tokens", 50))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
