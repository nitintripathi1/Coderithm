package com.coderithm.mcp.service;

import org.springframework.stereotype.Component;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
public class ReadOnlySqlValidator {

    private static final int MAX_QUERY_LENGTH = 4000;
    private static final Pattern ALLOWED_START = Pattern.compile("^(?i)(SELECT|WITH)\\b.*");
    private static final Pattern DOLLAR_QUOTE_OR_UNICODE_ESCAPE = Pattern.compile("(?i)(\\$[^$\\s]{0,32}\\$|\\bU&['\"]|\\\\x[0-9a-f]{2})");
    private static final Pattern FORBIDDEN_KEYWORDS = Pattern.compile(
            "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|CREATE|TRUNCATE|GRANT|REVOKE|MERGE|CALL|EXEC|EXECUTE|COPY|LOCK|VACUUM|REINDEX|SET|SHOW|DO|INTO|FOR\\s+UPDATE|FOR\\s+SHARE|FOR\\s+NO\\s+KEY\\s+UPDATE|FOR\\s+KEY\\s+SHARE|PG_SLEEP|PG_READ_FILE|PG_READ_BINARY_FILE|PG_LS_DIR|PG_STAT_FILE|PG_TERMINATE_BACKEND|PG_CANCEL_BACKEND|PG_RELOAD_CONF|SET_CONFIG|CURRENT_SETTING|INET_CLIENT_ADDR|QUERY_TO_XML|XMLTABLE|DBLINK|DBLINK_EXEC|LO_IMPORT|LO_EXPORT)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern RESTRICTED_SCHEMAS_AND_TABLES = Pattern.compile(
            "\\b(USERS|REFRESH_TOKENS|PENDING_ACTIONS|TOOL_AUDIT_LOGS|PG_CATALOG|INFORMATION_SCHEMA|PG_SHADOW|PG_AUTHID|PG_ROLES|PG_USER|PG_STAT_ACTIVITY|PG_SETTINGS)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TRAILING_LIMIT = Pattern.compile(
            "(?i)\\bLIMIT\\s+(\\d+)\\s*$");

    public ValidatedQuery validateAndNormalize(String rawQuery, int maxRows) {
        if (rawQuery == null || rawQuery.isBlank()) {
            throw new IllegalArgumentException("SQL query must not be blank");
        }
        if (containsControlChars(rawQuery)) {
            throw new IllegalArgumentException("SQL query contains disallowed control characters");
        }

        String trimmed = rawQuery.trim();
        if (trimmed.length() > MAX_QUERY_LENGTH) {
            throw new IllegalArgumentException("SQL query exceeds maximum length of " + MAX_QUERY_LENGTH + " characters");
        }
        if (trimmed.contains(";") || trimmed.contains("--") || trimmed.contains("/*") || trimmed.contains("*/")) {
            throw new IllegalArgumentException("Multiple statements, semicolons, and SQL comments are not permitted");
        }
        if (DOLLAR_QUOTE_OR_UNICODE_ESCAPE.matcher(trimmed).find()) {
            throw new IllegalArgumentException("Dollar-quoting and encoded escapes are not permitted in SQL queries");
        }
        if (!ALLOWED_START.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Only single read-only SELECT queries are allowed");
        }

        // Normalize quoted identifiers (e.g., "users" -> users, "public"."users" -> public.users) before checks
        String identifierNormalized = trimmed.replaceAll("\"([A-Za-z0-9_]+)\"", "$1");
        if (FORBIDDEN_KEYWORDS.matcher(identifierNormalized).find()) {
            throw new IllegalArgumentException("SQL query contains forbidden write, locking, or administrative keywords");
        }
        if (RESTRICTED_SCHEMAS_AND_TABLES.matcher(identifierNormalized).find()) {
            throw new IllegalArgumentException("Access to restricted security, system catalog, or audit tables is not permitted");
        }

        int effectiveLimit = maxRows;
        Matcher limitMatcher = TRAILING_LIMIT.matcher(trimmed);
        if (limitMatcher.find()) {
            long requested = Long.parseLong(limitMatcher.group(1));
            if (requested <= 0) {
                throw new IllegalArgumentException("LIMIT must be positive");
            }
            effectiveLimit = (int) Math.min(requested, maxRows);
        }

        String boundedSql = "SELECT * FROM (" + trimmed + ") AS mcp_readonly_subquery LIMIT " + effectiveLimit;
        return new ValidatedQuery(boundedSql, effectiveLimit);
    }

    private boolean containsControlChars(String sql) {
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if ((c < 0x20 && c != '\n' && c != '\r' && c != '\t') || c == 0x7F) {
                return true;
            }
        }
        return false;
    }

    public record ValidatedQuery(String boundedSql, int effectiveLimit) {
    }
}
