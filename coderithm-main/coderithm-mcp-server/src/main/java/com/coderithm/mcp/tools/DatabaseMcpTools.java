package com.coderithm.mcp.tools;

import com.coderithm.mcp.service.DatabaseMcpService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class DatabaseMcpTools {

    private final DatabaseMcpService databaseMcpService;

    public DatabaseMcpTools(DatabaseMcpService databaseMcpService) {
        this.databaseMcpService = databaseMcpService;
    }

    @Tool(name = "repo_stats", description = "Fetch indexed file, chunk, embedding, and ingestion status statistics for a repository UUID.")
    public DatabaseMcpService.RepoStatsResult repoStats(
            @ToolParam(description = "Repository UUID") String repoId) {
        UUID parsed;
        try {
            parsed = UUID.fromString(repoId != null ? repoId.trim() : "");
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid repoId UUID format");
        }
        return databaseMcpService.getRepoStats(parsed);
    }

    @Tool(name = "run_readonly_sql", description = "Execute a validated, bounded read-only SQL SELECT query against Coderithm repository metadata tables.")
    public DatabaseMcpService.SqlQueryResult runReadOnlySql(
            @ToolParam(description = "Single read-only SELECT SQL query") String query) {
        return databaseMcpService.runReadOnlySql(query);
    }
}
