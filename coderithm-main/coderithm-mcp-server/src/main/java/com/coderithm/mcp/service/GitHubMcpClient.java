package com.coderithm.mcp.service;

import com.coderithm.mcp.config.McpGitHubProperties;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class GitHubMcpClient {

    private static final Pattern REPO_PATTERN = Pattern.compile("^([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)$");

    private final RestClient restClient;
    private final McpGitHubProperties properties;
    private final McpOutputSanitizer outputSanitizer;

    public GitHubMcpClient(RestClient githubRestClient,
                           McpGitHubProperties properties,
                           McpOutputSanitizer outputSanitizer) {
        this.restClient = githubRestClient;
        this.properties = properties;
        this.outputSanitizer = outputSanitizer;
    }

    public List<PullRequestSummary> listOpenPrs(String repo) {
        RepoParts parts = parseRepo(repo);
        try {
            GitHubPrDto[] response = restClient.get()
                    .uri("/repos/{owner}/{name}/pulls?state=open&per_page=20", parts.owner(), parts.name())
                    .retrieve()
                    .body(GitHubPrDto[].class);
            if (response == null) {
                return List.of();
            }
            return java.util.Arrays.stream(response)
                    .map(pr -> new PullRequestSummary(
                            pr.number(),
                            outputSanitizer.sanitizeUntrustedText(pr.title()),
                            outputSanitizer.sanitizeUntrustedText(pr.state()),
                            outputSanitizer.sanitizeUntrustedText(pr.user() != null ? pr.user().login() : "unknown"),
                            outputSanitizer.sanitizeUntrustedText(pr.htmlUrl()),
                            pr.createdAt(),
                            pr.updatedAt()))
                    .toList();
        } catch (HttpStatusCodeException ex) {
            throw translateHttpError("list_open_prs", ex);
        }
    }

    public PullRequestDetail getPrSummary(String repo, int number) {
        RepoParts parts = parseRepo(repo);
        if (number <= 0) {
            throw new IllegalArgumentException("Pull request number must be positive");
        }
        try {
            GitHubPrDto pr = restClient.get()
                    .uri("/repos/{owner}/{name}/pulls/{number}", parts.owner(), parts.name(), number)
                    .retrieve()
                    .body(GitHubPrDto.class);
            if (pr == null) {
                throw new IllegalStateException("GitHub API returned an empty pull request response");
            }
            return new PullRequestDetail(
                    pr.number(),
                    outputSanitizer.sanitizeUntrustedText(pr.title()),
                    outputSanitizer.sanitizeUntrustedText(pr.state()),
                    outputSanitizer.sanitizeUntrustedText(pr.user() != null ? pr.user().login() : "unknown"),
                    pr.body() != null ? truncate(outputSanitizer.sanitizeUntrustedText(pr.body()), 2000) : "",
                    outputSanitizer.sanitizeUntrustedText(pr.htmlUrl()),
                    outputSanitizer.sanitizeUntrustedText(pr.mergeableState()),
                    pr.changedFiles(),
                    pr.additions(),
                    pr.deletions());
        } catch (HttpStatusCodeException ex) {
            throw translateHttpError("get_pr_summary", ex);
        }
    }

    public List<IssueSummary> searchIssues(String repo, String query) {
        RepoParts parts = parseRepo(repo);
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Issue search query must not be blank");
        }
        if (query.length() > 300) {
            throw new IllegalArgumentException("Issue search query must be at most 300 characters");
        }
        String qualifiedQuery = query.trim() + " repo:" + parts.owner() + "/" + parts.name();
        try {
            GitHubIssueSearchResponse response = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/search/issues")
                            .queryParam("q", qualifiedQuery)
                            .queryParam("per_page", 20)
                            .build())
                    .retrieve()
                    .body(GitHubIssueSearchResponse.class);
            if (response == null || response.items() == null) {
                return List.of();
            }
            return response.items().stream()
                    .map(item -> new IssueSummary(
                            item.number(),
                            outputSanitizer.sanitizeUntrustedText(item.title()),
                            outputSanitizer.sanitizeUntrustedText(item.state()),
                            outputSanitizer.sanitizeUntrustedText(item.user() != null ? item.user().login() : "unknown"),
                            outputSanitizer.sanitizeUntrustedText(item.htmlUrl()),
                            item.pullRequest() != null))
                    .toList();
        } catch (HttpStatusCodeException ex) {
            throw translateHttpError("search_issues", ex);
        }
    }

    public CreatedIssueResult createIssue(String repo, String title, String body) {
        RepoParts parts = parseRepo(repo);
        if (title == null || title.isBlank() || title.trim().length() > 256) {
            throw new IllegalArgumentException("Issue title must be between 1 and 256 characters");
        }
        if (body != null && body.length() > 20_000) {
            throw new IllegalArgumentException("Issue body must be at most 20000 characters");
        }
        if (properties.token() == null || properties.token().isBlank()) {
            throw new IllegalStateException("GITHUB_TOKEN is required on coderithm-mcp-server to execute create_issue");
        }

        try {
            GitHubIssueDto created = restClient.post()
                    .uri("/repos/{owner}/{name}/issues", parts.owner(), parts.name())
                    .body(new CreateIssuePayload(title.trim(), body == null ? "" : body))
                    .retrieve()
                    .body(GitHubIssueDto.class);
            if (created == null) {
                throw new IllegalStateException("GitHub API returned an empty response when creating issue");
            }
            return new CreatedIssueResult(
                    created.number(),
                    outputSanitizer.sanitizeUntrustedText(created.title()),
                    outputSanitizer.sanitizeUntrustedText(created.state()),
                    outputSanitizer.sanitizeUntrustedText(created.htmlUrl()));
        } catch (HttpStatusCodeException ex) {
            throw translateHttpError("create_issue", ex);
        }
    }

    private RepoParts parseRepo(String repo) {
        if (repo == null || repo.isBlank()) {
            throw new IllegalArgumentException("Repository must be specified in 'owner/name' format");
        }
        String trimmed = repo.trim();
        if (trimmed.contains("..")) {
            throw new IllegalArgumentException("Invalid repository path");
        }
        Matcher matcher = REPO_PATTERN.matcher(trimmed);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Repository must match 'owner/name' format");
        }
        return new RepoParts(matcher.group(1), matcher.group(2));
    }

    private IllegalStateException translateHttpError(String operation, HttpStatusCodeException ex) {
        return new IllegalStateException(
                "GitHub API call '" + operation + "' failed with HTTP status " + ex.getStatusCode().value());
    }

    private String truncate(String text, int maxLen) {
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }

    private record RepoParts(String owner, String name) {
    }

    private record CreateIssuePayload(String title, String body) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GitHubUserDto(String login) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GitHubPrDto(
            int number,
            String title,
            String state,
            String body,
            GitHubUserDto user,
            @JsonProperty("html_url") String htmlUrl,
            @JsonProperty("created_at") String createdAt,
            @JsonProperty("updated_at") String updatedAt,
            @JsonProperty("mergeable_state") String mergeableState,
            @JsonProperty("changed_files") Integer changedFiles,
            Integer additions,
            Integer deletions
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GitHubIssueSearchResponse(List<GitHubIssueDto> items) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record GitHubIssueDto(
            int number,
            String title,
            String state,
            GitHubUserDto user,
            @JsonProperty("html_url") String htmlUrl,
            @JsonProperty("pull_request") Object pullRequest
    ) {
    }

    public record PullRequestSummary(
            int number,
            String title,
            String state,
            String author,
            String url,
            String createdAt,
            String updatedAt
    ) {
    }

    public record PullRequestDetail(
            int number,
            String title,
            String state,
            String author,
            String body,
            String url,
            String mergeableState,
            Integer changedFiles,
            Integer additions,
            Integer deletions
    ) {
    }

    public record IssueSummary(
            int number,
            String title,
            String state,
            String author,
            String url,
            boolean isPullRequest
    ) {
    }

    public record CreatedIssueResult(
            int number,
            String title,
            String state,
            String url
    ) {
    }
}
