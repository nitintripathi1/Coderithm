package com.coderithm.mcp.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReadOnlySqlValidatorSecurityTest {

    private final ReadOnlySqlValidator validator = new ReadOnlySqlValidator();

    @ParameterizedTest
    @ValueSource(strings = {
            "SELECT * FROM \"users\"",
            "SELECT * FROM public.\"refresh_tokens\"",
            "SELECT * FROM \"pending_actions\"",
            "SELECT * FROM \"tool_audit_logs\"",
            "SELECT * FROM pg_catalog.pg_tables",
            "SELECT table_name FROM information_schema.tables",
            "SELECT * FROM pg_stat_activity",
            "SELECT current_setting('is_superuser')",
            "SELECT set_config('statement_timeout', '0', false)",
            "SELECT id FROM repos FOR UPDATE",
            "SELECT id FROM repos FOR SHARE",
            "SELECT id FROM repos FOR KEY SHARE",
            "SELECT id FROM repos FOR NO KEY UPDATE",
            "SELECT $$DROP TABLE repos$$",
            "SELECT U&'\\0075sers'",
            "SELECT pg_terminate_backend(123)",
            "SELECT * FROM query_to_xml('select 1', true, false, '')",
            "WITH d AS (DELETE FROM repos RETURNING *) SELECT * FROM d",
            "SELECT 1; DELETE FROM repos",
            "SELECT 1 -- bypass",
            "SELECT 1 /* bypass */"
    })
    void blocksSqlInjectionObfuscationAndRestrictedCatalogs(String maliciousQuery) {
        assertThatThrownBy(() -> validator.validateAndNormalize(maliciousQuery, 50))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsControlCharactersInSqlQuery() {
        assertThatThrownBy(() -> validator.validateAndNormalize("SELECT id FROM repos\u0000", 50))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> validator.validateAndNormalize("SELECT\u0007 id FROM repos", 50))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void permitsLegitimateReadOnlySelectQueries() {
        ReadOnlySqlValidator.ValidatedQuery result = validator.validateAndNormalize(
                "WITH active AS (SELECT id, name FROM repos WHERE status = 'READY') SELECT id, name FROM active ORDER BY name LIMIT 10",
                50);
        assertThat(result.effectiveLimit()).isEqualTo(10);
        assertThat(result.boundedSql()).contains("mcp_readonly_subquery LIMIT 10");
    }
}
