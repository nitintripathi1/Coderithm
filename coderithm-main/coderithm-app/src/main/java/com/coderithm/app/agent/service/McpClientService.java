package com.coderithm.app.agent.service;

import com.coderithm.app.agent.config.McpAgentProperties;
import com.coderithm.app.agent.domain.ToolAuditActionType;
import com.coderithm.app.agent.domain.ToolAuditOutcome;
import com.coderithm.app.common.security.PromptInjectionGuard;
import com.coderithm.app.common.security.SensitiveDataSanitizer;
import com.coderithm.app.observability.CoderithmMetrics;
import com.coderithm.app.repo.domain.RepositoryEntity;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientSseClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallback;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class McpClientService {

    private static final Logger log = LoggerFactory.getLogger(McpClientService.class);
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final McpAgentProperties properties;
    private final McpToolPolicy toolPolicy;
    private final ToolAuditService auditService;
    private final ObjectMapper objectMapper;
    private final PromptInjectionGuard promptInjectionGuard;
    private final SensitiveDataSanitizer sanitizer;
    private final CoderithmMetrics metrics;
    private final McpSyncClient autoConfiguredClient;

    private volatile String serverUrlOverride;
    private McpSyncClient activeClient;

    public McpClientService(McpAgentProperties properties,
                            McpToolPolicy toolPolicy,
                            ToolAuditService auditService,
                            ObjectMapper objectMapper,
                            PromptInjectionGuard promptInjectionGuard,
                            SensitiveDataSanitizer sanitizer,
                            CoderithmMetrics metrics,
                            ObjectProvider<List<McpSyncClient>> autoConfiguredClientsProvider) {
        this.properties = properties;
        this.toolPolicy = toolPolicy;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.promptInjectionGuard = promptInjectionGuard;
        this.sanitizer = sanitizer;
        this.metrics = metrics;
        List<McpSyncClient> clients = autoConfiguredClientsProvider.getIfAvailable(List::of);
        this.autoConfiguredClient = clients.isEmpty() ? null : clients.getFirst();
    }

    public synchronized void setServerUrlOverride(String url) {
        closeCustomClientIfAny();
        this.serverUrlOverride = url;
        this.activeClient = null;
    }

    public synchronized void resetConnection() {
        closeCustomClientIfAny();
        this.activeClient = null;
    }

    @PreDestroy
    public synchronized void shutdown() {
        closeCustomClientIfAny();
    }

    public List<DiscoveredMcpTool> discoverAllowedTools() {
        if (!properties.enabled()) {
            throw new McpIntegrationException("MCP client integration is disabled");
        }
        McpSyncClient client = obtainInitializedClient();
        try {
            McpSchema.ListToolsResult result = client.listTools();
            if (result == null || result.tools() == null) {
                return List.of();
            }
            return result.tools().stream()
                    .filter(tool -> toolPolicy.isAllowed(tool.name()))
                    .map(tool -> new DiscoveredMcpTool(
                            tool.name(),
                            tool.description(),
                            toolPolicy.isReadTool(tool.name()),
                            tool.inputSchema()))
                    .toList();
        } catch (Exception ex) {
            resetOnTransportFailure(client);
            throw new McpIntegrationException("Failed to discover tools from coderithm-mcp-server", ex);
        }
    }

    public List<ToolCallback> buildGuardedReadToolCallbacks(UUID userId,
                                                            RepositoryEntity ownedRepo,
                                                            List<ToolExecutionRecord> executionSink) {
        if (!properties.enabled()) {
            return List.of();
        }
        McpSyncClient client = obtainInitializedClient();
        McpSchema.ListToolsResult listResult;
        try {
            listResult = client.listTools();
        } catch (Exception ex) {
            resetOnTransportFailure(client);
            throw new McpIntegrationException("Failed to load MCP tool callbacks from coderithm-mcp-server", ex);
        }

        if (listResult == null || listResult.tools() == null) {
            return List.of();
        }

        List<ToolCallback> guarded = new ArrayList<>();
        for (McpSchema.Tool tool : listResult.tools()) {
            if (!toolPolicy.isReadTool(tool.name())) {
                // Write tools must NEVER execute automatically inside ChatClient tool calling.
                continue;
            }
            ToolCallback rawCallback = new SyncMcpToolCallback(client, tool);
            ToolDefinition canonicalDefinition = ToolDefinition.builder()
                    .name(tool.name())
                    .description(tool.description() != null ? tool.description() : tool.name())
                    .inputSchema(serializeSchemaSafely(tool.inputSchema()))
                    .build();
            guarded.add(new GuardedReadToolCallback(
                    rawCallback, canonicalDefinition, userId, ownedRepo, executionSink));
        }
        return guarded;
    }

    private String serializeSchemaSafely(McpSchema.JsonSchema schema) {
        if (schema == null) {
            return "{\"type\":\"object\"}";
        }
        try {
            return objectMapper.writeValueAsString(schema);
        } catch (Exception ex) {
            return "{\"type\":\"object\"}";
        }
    }

    public String executeToolDirect(String toolName, Map<String, Object> validatedArguments) {
        toolPolicy.assertToolAllowed(toolName);
        if (!properties.enabled()) {
            throw new McpIntegrationException("MCP client integration is disabled");
        }
        McpSyncClient client = obtainInitializedClient();
        try {
            McpSchema.CallToolResult result = client.callTool(
                    new McpSchema.CallToolRequest(toolName, validatedArguments));
            String output = promptInjectionGuard.sanitizeUntrustedContext(extractTextContent(result));
            if (Boolean.TRUE.equals(result.isError())) {
                throw new McpIntegrationException(
                        "MCP tool '" + toolName + "' returned an error: " + sanitizer.sanitizeErrorMessage(output));
            }
            return output;
        } catch (McpIntegrationException ex) {
            throw ex;
        } catch (Exception ex) {
            resetOnTransportFailure(client);
            throw new McpIntegrationException("MCP tool execution failed for '" + toolName + "'", ex);
        }
    }

    private synchronized McpSyncClient obtainInitializedClient() {
        String effectiveUrl = (serverUrlOverride != null && !serverUrlOverride.isBlank())
                ? serverUrlOverride.trim()
                : properties.serverUrl();

        if (activeClient != null && activeClient.isInitialized()) {
            return activeClient;
        }

        if (serverUrlOverride == null && autoConfiguredClient != null) {
            try {
                if (!autoConfiguredClient.isInitialized()) {
                    autoConfiguredClient.initialize();
                }
                activeClient = autoConfiguredClient;
                return activeClient;
            } catch (Exception ex) {
                log.warn("Auto-configured MCP client initialization failed for {}: {}", effectiveUrl, ex.getMessage());
            }
        }

        try {
            HttpClientSseClientTransport transport = HttpClientSseClientTransport.builder(effectiveUrl)
                    .objectMapper(objectMapper)
                    .build();
            McpSyncClient created = McpClient.sync(transport)
                    .requestTimeout(Duration.ofSeconds(properties.requestTimeoutSeconds()))
                    .build();
            created.initialize();
            activeClient = created;
            return activeClient;
        } catch (Exception ex) {
            throw new McpIntegrationException(
                    "Unable to connect to coderithm-mcp-server at " + effectiveUrl, ex);
        }
    }

    private synchronized void resetOnTransportFailure(McpSyncClient failedClient) {
        if (activeClient == failedClient) {
            closeCustomClientIfAny();
            activeClient = null;
        }
    }

    private void closeCustomClientIfAny() {
        if (activeClient != null && activeClient != autoConfiguredClient) {
            try {
                activeClient.closeGracefully();
            } catch (Exception ignored) {
                // Best-effort transport close
            }
        }
    }

    private String extractTextContent(McpSchema.CallToolResult result) {
        if (result == null || result.content() == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (McpSchema.Content content : result.content()) {
            if (content instanceof McpSchema.TextContent textContent && textContent.text() != null) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(textContent.text());
            }
        }
        return sb.toString();
    }

    private final class GuardedReadToolCallback implements ToolCallback {

        private final ToolCallback delegate;
        private final ToolDefinition toolDefinition;
        private final UUID userId;
        private final RepositoryEntity ownedRepo;
        private final List<ToolExecutionRecord> executionSink;

        private GuardedReadToolCallback(ToolCallback delegate,
                                        ToolDefinition toolDefinition,
                                        UUID userId,
                                        RepositoryEntity ownedRepo,
                                        List<ToolExecutionRecord> executionSink) {
            this.delegate = delegate;
            this.toolDefinition = toolDefinition;
            this.userId = userId;
            this.ownedRepo = ownedRepo;
            this.executionSink = executionSink;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return toolDefinition;
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String toolInput) {
            String toolName = toolDefinition.name();
            long startNanos = System.nanoTime();
            Map<String, Object> parsedArgs = parseArgsSafely(toolInput, toolName);
            Map<String, Object> scopedArgs;
            try {
                scopedArgs = toolPolicy.validateAndScopeArguments(toolName, parsedArgs, ownedRepo);
                String serializedArgs = objectMapper.writeValueAsString(scopedArgs);
                String rawOutput = delegate.call(serializedArgs);
                String safeOutput = promptInjectionGuard.sanitizeUntrustedContext(rawOutput);
                long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;

                auditService.record(userId, ownedRepo.getId(), null, toolName, ToolAuditActionType.READ,
                        scopedArgs, ToolAuditOutcome.SUCCESS, safeOutput, null, durationMs);
                metrics.recordMcpToolExecution(toolName, "read", "success", System.nanoTime() - startNanos);
                executionSink.add(new ToolExecutionRecord(toolName, scopedArgs, ToolAuditOutcome.SUCCESS, safeOutput, durationMs));
                return safeOutput != null ? safeOutput : "";
            } catch (Exception ex) {
                long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
                String safeErr = sanitizer.sanitizeErrorMessage(ex.getMessage());
                auditService.record(userId, ownedRepo.getId(), null, toolName, ToolAuditActionType.READ,
                        parsedArgs, ToolAuditOutcome.FAILED, null, safeErr, durationMs);
                metrics.recordMcpToolExecution(toolName, "read", "failed", System.nanoTime() - startNanos);
                executionSink.add(new ToolExecutionRecord(
                        toolName, parsedArgs, ToolAuditOutcome.FAILED, safeErr, durationMs));
                if (ex instanceof com.coderithm.app.common.exception.BadRequestException
                        || ex instanceof com.coderithm.app.common.exception.ForbiddenException
                        || ex instanceof McpIntegrationException) {
                    throw (RuntimeException) ex;
                }
                throw new McpIntegrationException("MCP tool '" + toolName + "' execution failed: " + safeErr, ex);
            }
        }

        private Map<String, Object> parseArgsSafely(String rawJson, String toolName) {
            if (rawJson == null || rawJson.isBlank()) {
                return Map.of();
            }
            try {
                return objectMapper.readValue(rawJson, MAP_TYPE);
            } catch (Exception ex) {
                throw new McpIntegrationException("Invalid JSON tool arguments for '" + toolName + "'", ex);
            }
        }
    }

    public record DiscoveredMcpTool(
            String name,
            String description,
            boolean readOnly,
            McpSchema.JsonSchema inputSchema
    ) {
    }

    public record ToolExecutionRecord(
            String toolName,
            Map<String, Object> arguments,
            ToolAuditOutcome outcome,
            String output,
            long durationMs
    ) {
    }
}
