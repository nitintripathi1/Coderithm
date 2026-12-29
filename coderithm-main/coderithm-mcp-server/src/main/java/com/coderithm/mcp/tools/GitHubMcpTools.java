package com.coderithm.mcp.tools;

import com.coderithm.mcp.service.GitHubMcpClient;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class GitHubMcpTools {

    private final GitHubMcpClient gitHubMcpClient;

    public GitHubMcpTools(GitHubMcpClient gitHubMcpClient) {
        this.gitHubMcpClient = gitHubMcpClient;
    }

    @Tool(name = "list_open_prs", description = "List open pull requests for a GitHub repository (owner/name).")
    public List<GitHubMcpClient.PullRequestSummary> listOpenPrs(
            @ToolParam(description = "GitHub repository in 'owner/name' format") String repo) {
        return gitHubMcpClient.listOpenPrs(repo);
    }

    @Tool(name = "get_pr_summary", description = "Get detailed summary metadata for a specific GitHub pull request number.")
    public GitHubMcpClient.PullRequestDetail getPrSummary(
            @ToolParam(description = "GitHub repository in 'owner/name' format") String repo,
            @ToolParam(description = "Pull request number") int number) {
        return gitHubMcpClient.getPrSummary(repo, number);
    }

    @Tool(name = "search_issues", description = "Search issues and pull requests in a GitHub repository.")
    public List<GitHubMcpClient.IssueSummary> searchIssues(
            @ToolParam(description = "GitHub repository in 'owner/name' format") String repo,
            @ToolParam(description = "Issue search query text") String query) {
        return gitHubMcpClient.searchIssues(repo, query);
    }

    @Tool(name = "create_issue", description = "Create a new GitHub issue in a repository (write operation requiring prior confirmation).")
    public GitHubMcpClient.CreatedIssueResult createIssue(
            @ToolParam(description = "GitHub repository in 'owner/name' format") String repo,
            @ToolParam(description = "Issue title") String title,
            @ToolParam(description = "Issue body description") String body) {
        return gitHubMcpClient.createIssue(repo, title, body);
    }
}
