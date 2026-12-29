package com.coderithm.app.agent.service;

import com.coderithm.app.common.exception.BadRequestException;
import com.coderithm.app.common.exception.ForbiddenException;
import com.coderithm.app.repo.domain.RepositoryEntity;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@Component
public class McpToolPolicy {

    public static final Set<String> READ_TOOLS = Set.of(
            "list_open_prs",
            "get_pr_summary",
            "search_issues",
            "repo_stats",
            "run_readonly_sql"
    );

    public static final Set<String> WRITE_TOOLS = Set.of("create_issue");

    public static final Set<String> ALL_ALLOWED_TOOLS = Set.of(
            "list_open_prs",
            "get_pr_summary",
            "search_issues",
            "repo_stats",
            "run_readonly_sql",
            "create_issue"
    );

    private static final Pattern OWNER_REPO_PATTERN = Pattern.compile("^([A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+)$");
    private static final Pattern ALLOWED_SELECT_START = Pattern.compile("^(?i)(SELECT|WITH)\\b.*");
    private static final Pattern DOLLAR_QUOTE_OR_UNICODE_ESCAPE = Pattern.compile("(?i)(\\$[^$\\s]{0,32}\\$|\\bU&['\"]|\\\\x[0-9a-f]{2})");
    private static final Pattern FORBIDDEN_SQL_KEYWORDS = Pattern.compile(
            "\\b(INSERT|UPDATE|DELETE|DROP|ALTER|CREATE|TRUNCATE|GRANT|REVOKE|MERGE|CALL|EXEC|EXECUTE|COPY|LOCK|VACUUM|REINDEX|SET|SHOW|DO|INTO|FOR\\s+UPDATE|FOR\\s+SHARE|FOR\\s+NO\\s+KEY\\s+UPDATE|FOR\\s+KEY\\s+SHARE|PG_SLEEP|PG_READ_FILE|PG_READ_BINARY_FILE|PG_LS_DIR|PG_STAT_FILE|PG_TERMINATE_BACKEND|PG_CANCEL_BACKEND|PG_RELOAD_CONF|SET_CONFIG|CURRENT_SETTING|INET_CLIENT_ADDR|QUERY_TO_XML|XMLTABLE|DBLINK|DBLINK_EXEC|LO_IMPORT|LO_EXPORT)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern RESTRICTED_TABLES = Pattern.compile(
            "\\b(USERS|REFRESH_TOKENS|PENDING_ACTIONS|TOOL_AUDIT_LOGS|PG_CATALOG|INFORMATION_SCHEMA|PG_SHADOW|PG_AUTHID|PG_ROLES|PG_USER|PG_STAT_ACTIVITY|PG_SETTINGS)\\b",
            Pattern.CASE_INSENSITIVE);

    public boolean isAllowed(String toolName) {
        return toolName != null && ALL_ALLOWED_TOOLS.contains(toolName);
    }

    public boolean isReadTool(String toolName) {
        return toolName != null && READ_TOOLS.contains(toolName);
    }

    public boolean isWriteTool(String toolName) {
        return toolName != null && WRITE_TOOLS.contains(toolName);
    }

    public void assertToolAllowed(String toolName) {
        if (!isAllowed(toolName)) {
            throw new BadRequestException("Tool is not allow-listed: " + toolName);
        }
    }

    public String extractExpectedOwnerRepo(RepositoryEntity ownedRepo) {
        String githubUrl = ownedRepo.getGithubUrl();
        String prefix = "https://github.com/";
        if (githubUrl != null && githubUrl.startsWith(prefix)) {
            String candidate = githubUrl.substring(prefix.length()).replaceAll("/+$", "");
            if (candidate.endsWith(".git")) {
                candidate = candidate.substring(0, candidate.length() - 4);
            }
            if (OWNER_REPO_PATTERN.matcher(candidate).matches()) {
                return candidate;
            }
        }
        String name = ownedRepo.getName();
        if (name != null && OWNER_REPO_PATTERN.matcher(name.trim()).matches()) {
            return name.trim();
        }
        throw new BadRequestException("Repository does not have a valid GitHub 'owner/name' identifier");
    }

    public Map<String, Object> validateAndScopeArguments(String toolName,
                                                         Map<String, Object> rawArguments,
                                                         RepositoryEntity ownedRepo) {
        assertToolAllowed(toolName);
        Map<String, Object> args = rawArguments != null ? new LinkedHashMap<>(rawArguments) : new LinkedHashMap<>();

        return switch (toolName) {
            case "list_open_prs" -> Map.of("repo", resolveAndCheckRepo(args.get("repo"), ownedRepo));
            case "get_pr_summary" -> {
                String repo = resolveAndCheckRepo(args.get("repo"), ownedRepo);
                int number = parsePositiveInt(args.get("number"), "number");
                yield Map.of("repo", repo, "number", number);
            }
            case "search_issues" -> {
                String repo = resolveAndCheckRepo(args.get("repo"), ownedRepo);
                String query = requireNonBlankString(args.get("query"), "query", 300);
                yield Map.of("repo", repo, "query", query);
            }
            case "create_issue" -> {
                String repo = resolveAndCheckRepo(args.get("repo"), ownedRepo);
                String title = requireNonBlankString(args.get("title"), "title", 256);
                String body = optionalBoundedString(args.get("body"), "body", 20_000);
                yield Map.of("repo", repo, "title", title, "body", body);
            }
            case "repo_stats" -> {
                UUID expectedId = ownedRepo.getId();
                Object rawRepoId = args.get("repoId");
                if (rawRepoId != null && !rawRepoId.toString().isBlank()) {
                    UUID requested;
                    try {
                        requested = UUID.fromString(rawRepoId.toString().trim());
                    } catch (IllegalArgumentException ex) {
                        throw new BadRequestException("Invalid repoId UUID format");
                    }
                    if (!expectedId.equals(requested)) {
                        throw new ForbiddenException("Tool repoId does not match the owned repository");
                    }
                }
                yield Map.of("repoId", expectedId.toString());
            }
            case "run_readonly_sql" -> {
                String sql = requireNonBlankString(args.get("query"), "query", 4000);
                validateSelectSql(sql);
                yield Map.of("query", sql);
            }
            default -> throw new BadRequestException("Unsupported tool: " + toolName);
        };
    }

    private String resolveAndCheckRepo(Object rawRepo, RepositoryEntity ownedRepo) {
        String expected = extractExpectedOwnerRepo(ownedRepo);
        if (rawRepo == null || rawRepo.toString().isBlank()) {
            return expected;
        }
        String provided = rawRepo.toString().trim();
        if (!expected.equalsIgnoreCase(provided)) {
            throw new ForbiddenException(
                    "Repository scope violation: tool argument '" + provided + "' does not match '" + expected + "'");
        }
        return expected;
    }

    private int parsePositiveInt(Object raw, String field) {
        if (raw == null) {
            throw new BadRequestException("Argument '" + field + "' is required");
        }
        int parsed;
        if (raw instanceof Number n) {
            parsed = n.intValue();
        } else {
            try {
                parsed = Integer.parseInt(raw.toString().trim());
            } catch (NumberFormatException ex) {
                throw new BadRequestException("Argument '" + field + "' must be a positive integer");
            }
        }
        if (parsed <= 0) {
            throw new BadRequestException("Argument '" + field + "' must be positive");
        }
        return parsed;
    }

    private String requireNonBlankString(Object raw, String field, int maxLen) {
        if (raw == null || raw.toString().isBlank()) {
            throw new BadRequestException("Argument '" + field + "' is required");
        }
        String trimmed = raw.toString().trim();
        if (trimmed.length() > maxLen) {
            throw new BadRequestException("Argument '" + field + "' exceeds " + maxLen + " characters");
        }
        return trimmed;
    }

    private String optionalBoundedString(Object raw, String field, int maxLen) {
        if (raw == null) {
            return "";
        }
        String value = raw.toString();
        if (value.length() > maxLen) {
            throw new BadRequestException("Argument '" + field + "' exceeds " + maxLen + " characters");
        }
        return value;
    }

    private void validateSelectSql(String sql) {
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if ((c < 0x20 && c != '\n' && c != '\r' && c != '\t') || c == 0x7F) {
                throw new BadRequestException("SQL query contains disallowed control characters");
            }
        }
        if (sql.contains(";") || sql.contains("--") || sql.contains("/*") || sql.contains("*/")) {
            throw new BadRequestException("Multiple SQL statements, semicolons, and comments are not permitted");
        }
        if (DOLLAR_QUOTE_OR_UNICODE_ESCAPE.matcher(sql).find()) {
            throw new BadRequestException("Dollar-quoting and encoded escapes are not permitted in SQL queries");
        }
        if (!ALLOWED_SELECT_START.matcher(sql).matches()) {
            throw new BadRequestException("Only validated SELECT queries are allowed");
        }
        String identifierNormalized = sql.replaceAll("\"([A-Za-z0-9_]+)\"", "$1");
        if (FORBIDDEN_SQL_KEYWORDS.matcher(identifierNormalized).find()) {
            throw new BadRequestException("SQL query contains forbidden write, locking, or administrative keywords");
        }
        if (RESTRICTED_TABLES.matcher(identifierNormalized).find()) {
            throw new BadRequestException("Access to restricted security, system catalog, or audit tables is not permitted");
        }
    }
}
