package com.coderithm.app.agent.api;

import com.coderithm.app.agent.api.dto.ActionDecisionRequest;
import com.coderithm.app.agent.api.dto.AgentRequest;
import com.coderithm.app.agent.api.dto.AgentResponse;
import com.coderithm.app.agent.api.dto.PendingActionResponse;
import com.coderithm.app.agent.api.dto.ToolAuditLogResponse;
import com.coderithm.app.agent.service.AgentOrchestrationService;
import com.coderithm.app.agent.service.McpClientService;
import com.coderithm.app.agent.service.PendingActionService;
import com.coderithm.app.agent.service.ToolAuditService;
import com.coderithm.app.common.security.AuthenticatedUser;
import com.coderithm.app.repo.service.RepoService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentOrchestrationService orchestrationService;
    private final McpClientService mcpClientService;
    private final PendingActionService pendingActionService;
    private final ToolAuditService toolAuditService;
    private final RepoService repoService;

    public AgentController(AgentOrchestrationService orchestrationService,
                           McpClientService mcpClientService,
                           PendingActionService pendingActionService,
                           ToolAuditService toolAuditService,
                           RepoService repoService) {
        this.orchestrationService = orchestrationService;
        this.mcpClientService = mcpClientService;
        this.pendingActionService = pendingActionService;
        this.toolAuditService = toolAuditService;
        this.repoService = repoService;
    }

    @PostMapping
    public AgentResponse runAgent(@Valid @RequestBody AgentRequest request,
                                  @AuthenticationPrincipal AuthenticatedUser currentUser) {
        return orchestrationService.execute(currentUser.userId(), request);
    }

    @GetMapping("/tools")
    public List<McpClientService.DiscoveredMcpTool> listDiscoveredTools() {
        return mcpClientService.discoverAllowedTools();
    }

    @GetMapping("/actions")
    public List<PendingActionResponse> listActions(
            @RequestParam(name = "repoId", required = false) UUID repoId,
            @AuthenticationPrincipal AuthenticatedUser currentUser) {
        return pendingActionService.listActions(currentUser.userId(), repoId);
    }

    @GetMapping("/actions/{actionId}")
    public PendingActionResponse getAction(
            @PathVariable("actionId") UUID actionId,
            @AuthenticationPrincipal AuthenticatedUser currentUser) {
        return pendingActionService.getAction(actionId, currentUser.userId());
    }

    @PostMapping("/actions/{actionId}/confirm")
    public PendingActionResponse confirmAction(
            @PathVariable("actionId") UUID actionId,
            @AuthenticationPrincipal AuthenticatedUser currentUser) {
        return pendingActionService.confirmAction(actionId, currentUser.userId());
    }

    @PostMapping("/actions/{actionId}/reject")
    public PendingActionResponse rejectAction(
            @PathVariable("actionId") UUID actionId,
            @Valid @RequestBody(required = false) ActionDecisionRequest request,
            @AuthenticationPrincipal AuthenticatedUser currentUser) {
        String reason = request != null ? request.reason() : null;
        return pendingActionService.rejectAction(actionId, currentUser.userId(), reason);
    }

    @GetMapping("/audit-logs")
    public List<ToolAuditLogResponse> listAuditLogs(
            @RequestParam(name = "repoId", required = false) UUID repoId,
            @AuthenticationPrincipal AuthenticatedUser currentUser) {
        if (repoId != null) {
            repoService.getOwnedRepoEntity(repoId, currentUser.userId());
        }
        return toolAuditService.listAuditLogs(currentUser.userId(), repoId)
                .stream()
                .map(ToolAuditLogResponse::from)
                .toList();
    }
}
