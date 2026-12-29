package com.coderithm.app.agent.service;

import com.coderithm.app.agent.domain.AgentRoute;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Component
public class AgentIntentRouter {

    private static final List<String> ACTION_KEYWORDS = List.of(
            "pull request",
            "open pr",
            "open prs",
            "list pr",
            "list prs",
            "list_open_prs",
            "get_pr_summary",
            "pr summary",
            "pr #",
            "search_issues",
            "search issue",
            "list issue",
            "open issue",
            "create_issue",
            "create issue",
            "create an issue",
            "open an issue",
            "file an issue",
            "repo_stats",
            "repo stats",
            "repository stats",
            "repository statistics",
            "run_readonly_sql",
            "readonly sql",
            "read-only sql",
            "sql query",
            "query database"
    );

    private static final List<String> QUESTION_KEYWORDS = List.of(
            "how does",
            "how is",
            "where is",
            "explain",
            "describe",
            "summarize code",
            "compare",
            "what dependencies",
            "what table",
            "what config",
            "in code",
            "in this repo",
            "in the codebase",
            "architecture",
            "authentication"
    );

    private static final Pattern SQL_SELECT_PATTERN = Pattern.compile("\\bSELECT\\b.+\\bFROM\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CODE_SYMBOL_OR_PATH = Pattern.compile("([a-z][A-Z]|\\.(java|yml|yaml|md|sql)\\b|src/)");

    public AgentRoute classify(String prompt, AgentRoute routeHint) {
        if (routeHint != null) {
            return routeHint;
        }
        if (prompt == null || prompt.isBlank()) {
            return AgentRoute.QUESTION;
        }
        String lower = prompt.toLowerCase(Locale.ROOT);
        boolean hasAction = ACTION_KEYWORDS.stream().anyMatch(lower::contains)
                || SQL_SELECT_PATTERN.matcher(prompt).find();
        boolean hasQuestion = QUESTION_KEYWORDS.stream().anyMatch(lower::contains)
                || CODE_SYMBOL_OR_PATH.matcher(prompt).find();

        if (hasAction && hasQuestion) {
            return AgentRoute.BOTH;
        }
        if (hasAction) {
            return AgentRoute.ACTION;
        }
        return AgentRoute.QUESTION;
    }
}
