package com.coderithm.mcp.config;

import com.coderithm.mcp.tools.DatabaseMcpTools;
import com.coderithm.mcp.tools.GitHubMcpTools;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
@EnableConfigurationProperties({McpGitHubProperties.class, McpSqlProperties.class})
public class McpServerConfig {

    @Bean
    public RestClient githubRestClient(RestClient.Builder builder, McpGitHubProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(properties.connectTimeoutSeconds()));
        requestFactory.setReadTimeout(Duration.ofSeconds(properties.readTimeoutSeconds()));

        RestClient.Builder configured = builder
                .clone()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .defaultHeader(HttpHeaders.USER_AGENT, "Coderithm-MCP-Server/0.1");

        if (properties.token() != null && !properties.token().isBlank()) {
            configured.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.token().trim());
        }
        return configured.build();
    }

    @Bean
    public ToolCallbackProvider coderithmToolCallbackProvider(GitHubMcpTools gitHubMcpTools,
                                                             DatabaseMcpTools databaseMcpTools) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(gitHubMcpTools, databaseMcpTools)
                .build();
    }
}
