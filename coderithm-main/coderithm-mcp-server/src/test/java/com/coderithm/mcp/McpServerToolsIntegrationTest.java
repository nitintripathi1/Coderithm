package com.coderithm.mcp;

import com.sun.net.httpserver.HttpServer;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class McpServerToolsIntegrationTest {

    private static final UUID SAMPLE_REPO_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16")
                    .asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("coderithm_mcp_tools_test")
            .withUsername("test")
            .withPassword("test");

    private static final HttpServer GITHUB_STUB;

    static {
        POSTGRES.start();
        initializeSchemaAndReadOnlyRole();
        try {
            GITHUB_STUB = HttpServer.create(new InetSocketAddress(0), 0);
            GITHUB_STUB.createContext("/repos/acme/demo/pulls", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.endsWith("/pulls")) {
                    respondJson(exchange, 200, """
                            [{"number":42,"title":"Add MCP integration","state":"open","user":{"login":"alice"},
                              "html_url":"https://github.com/acme/demo/pull/42",
                              "created_at":"2026-01-01T00:00:00Z","updated_at":"2026-01-02T00:00:00Z"}]
                            """);
                } else {
                    respondJson(exchange, 200, """
                            {"number":42,"title":"Add MCP integration","state":"open","body":"Implements SSE MCP",
                             "user":{"login":"alice"},"html_url":"https://github.com/acme/demo/pull/42",
                             "mergeable_state":"clean","changed_files":5,"additions":120,"deletions":14}
                            """);
                }
            });
            GITHUB_STUB.createContext("/search/issues", exchange -> respondJson(exchange, 200, """
                    {"items":[{"number":7,"title":"JWT refresh race condition","state":"open",
                               "user":{"login":"bob"},"html_url":"https://github.com/acme/demo/issues/7"}]}
                    """));
            GITHUB_STUB.createContext("/repos/acme/demo/issues", exchange -> {
                if ("POST".equalsIgnoreCase(exchange.getRequestMethod())) {
                    respondJson(exchange, 201, """
                            {"number":101,"title":"Created via MCP","state":"open",
                             "html_url":"https://github.com/acme/demo/issues/101"}
                            """);
                } else {
                    respondJson(exchange, 405, "{\"message\":\"Method Not Allowed\"}");
                }
            });
            GITHUB_STUB.start();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed starting GitHub stub HTTP server", ex);
        }
    }

    @AfterAll
    static void tearDown() {
        GITHUB_STUB.stop(0);
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "coderithm_readonly");
        registry.add("spring.datasource.password", () -> "coderithm_readonly");
        registry.add("coderithm.mcp.github.base-url", () -> "http://localhost:" + GITHUB_STUB.getAddress().getPort());
        registry.add("coderithm.mcp.github.token", () -> "test-github-token");
    }

    @LocalServerPort
    private int port;

    @Test
    void exposesAllSixToolsOverRealMcpSseAndEnforcesReadOnlySqlRole() throws Exception {
        HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder("http://localhost:" + port)
                .build();
        try (McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(10))
                .build()) {
            client.initialize();

            McpSchema.ListToolsResult toolsResult = client.listTools();
            List<String> toolNames = toolsResult.tools().stream()
                    .map(McpSchema.Tool::name)
                    .toList();
            assertThat(toolNames).containsExactlyInAnyOrder(
                    "list_open_prs",
                    "get_pr_summary",
                    "search_issues",
                    "repo_stats",
                    "run_readonly_sql",
                    "create_issue"
            );

            McpSchema.CallToolResult prs = client.callTool(
                    new McpSchema.CallToolRequest("list_open_prs", Map.of("repo", "acme/demo")));
            assertThat(prs.isError()).isFalse();
            assertThat(extractText(prs)).contains("Add MCP integration").contains("42");

            McpSchema.CallToolResult prSummary = client.callTool(
                    new McpSchema.CallToolRequest("get_pr_summary", Map.of("repo", "acme/demo", "number", 42)));
            assertThat(prSummary.isError()).isFalse();
            assertThat(extractText(prSummary)).contains("Implements SSE MCP");

            McpSchema.CallToolResult issues = client.callTool(
                    new McpSchema.CallToolRequest("search_issues", Map.of("repo", "acme/demo", "query", "JWT")));
            assertThat(issues.isError()).isFalse();
            assertThat(extractText(issues)).contains("JWT refresh race condition");

            McpSchema.CallToolResult stats = client.callTool(
                    new McpSchema.CallToolRequest("repo_stats", Map.of("repoId", SAMPLE_REPO_ID.toString())));
            assertThat(stats.isError()).isFalse();
            assertThat(extractText(stats)).contains("acme/demo").contains("\"chunksCount\":2");

            McpSchema.CallToolResult sqlOk = client.callTool(
                    new McpSchema.CallToolRequest("run_readonly_sql",
                            Map.of("query", "SELECT id, name, status FROM repos")));
            assertThat(sqlOk.isError()).isFalse();
            assertThat(extractText(sqlOk)).contains("acme/demo");

            McpSchema.CallToolResult sqlWriteBlocked = client.callTool(
                    new McpSchema.CallToolRequest("run_readonly_sql",
                            Map.of("query", "DELETE FROM repos")));
            assertThat(sqlWriteBlocked.isError()).isTrue();

            McpSchema.CallToolResult created = client.callTool(
                    new McpSchema.CallToolRequest("create_issue",
                            Map.of("repo", "acme/demo", "title", "Created via MCP", "body", "Details")));
            assertThat(created.isError()).isFalse();
            assertThat(extractText(created)).contains("101").contains("Created via MCP");
        }

        // Verify PostgreSQL coderithm_readonly database account directly refuses writes and users table access
        try (Connection roConn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), "coderithm_readonly", "coderithm_readonly");
             Statement stmt = roConn.createStatement()) {
            assertThatThrownBy(() -> stmt.execute("DELETE FROM repos"))
                    .isInstanceOf(SQLException.class);
            assertThatThrownBy(() -> stmt.execute("SELECT email FROM users"))
                    .isInstanceOf(SQLException.class);
        }
    }

    private static String extractText(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .findFirst()
                .orElse("");
    }

    private static void respondJson(com.sun.net.httpserver.HttpExchange exchange, int status, String json)
            throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void initializeSchemaAndReadOnlyRole() {
        try (Connection conn = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE EXTENSION IF NOT EXISTS vector;
                    CREATE TABLE users (id UUID PRIMARY KEY, email VARCHAR(255) NOT NULL);
                    CREATE TABLE repos (
                        id UUID PRIMARY KEY,
                        owner_id UUID NOT NULL,
                        name VARCHAR(255) NOT NULL,
                        github_url VARCHAR(500) NOT NULL,
                        default_branch VARCHAR(100) NOT NULL,
                        status VARCHAR(30) NOT NULL
                    );
                    CREATE TABLE ingestion_jobs (
                        id UUID PRIMARY KEY,
                        repo_id UUID NOT NULL,
                        status VARCHAR(30) NOT NULL,
                        commit_sha VARCHAR(64),
                        created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
                    );
                    CREATE TABLE indexed_files (id UUID PRIMARY KEY, repo_id UUID NOT NULL);
                    CREATE TABLE code_chunks (id UUID PRIMARY KEY, repo_id UUID NOT NULL);
                    CREATE TABLE chunk_embeddings (chunk_id UUID PRIMARY KEY, repo_id UUID NOT NULL);
                    CREATE ROLE coderithm_readonly LOGIN PASSWORD 'coderithm_readonly';
                    GRANT CONNECT ON DATABASE coderithm_mcp_tools_test TO coderithm_readonly;
                    GRANT USAGE ON SCHEMA public TO coderithm_readonly;
                    GRANT SELECT ON TABLE repos, indexed_files, code_chunks, chunk_embeddings, ingestion_jobs
                        TO coderithm_readonly;
                    ALTER ROLE coderithm_readonly SET default_transaction_read_only = on;
                    INSERT INTO users (id, email) VALUES ('11111111-1111-1111-1111-111111111111', 'a@b.io');
                    INSERT INTO repos (id, owner_id, name, github_url, default_branch, status)
                        VALUES ('aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', '11111111-1111-1111-1111-111111111111',
                                'acme/demo', 'https://github.com/acme/demo', 'main', 'READY');
                    INSERT INTO indexed_files (id, repo_id) VALUES (gen_random_uuid(), 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa');
                    INSERT INTO code_chunks (id, repo_id) VALUES (gen_random_uuid(), 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa'),
                                                                 (gen_random_uuid(), 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa');
                    INSERT INTO chunk_embeddings (chunk_id, repo_id)
                        SELECT id, repo_id FROM code_chunks;
                    INSERT INTO ingestion_jobs (id, repo_id, status, commit_sha)
                        VALUES (gen_random_uuid(), 'aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa', 'COMPLETED', 'abc123');
                    """);
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed initializing MCP server test DB", ex);
        }
    }
}
