package com.coderithm.app.rag.api;

import com.coderithm.app.common.exception.ResourceNotFoundException;
import com.coderithm.app.common.security.AuthenticatedUser;
import com.coderithm.app.common.security.SensitiveDataSanitizer;
import com.coderithm.app.ingestion.domain.CodeChunk;
import com.coderithm.app.ingestion.repository.CodeChunkRepository;
import com.coderithm.app.rag.api.dto.ConversationDetailResponse;
import com.coderithm.app.rag.api.dto.ConversationSummaryResponse;
import com.coderithm.app.rag.api.dto.HybridSearchRequest;
import com.coderithm.app.rag.api.dto.RagChatRequest;
import com.coderithm.app.rag.api.dto.RagChatResponse;
import com.coderithm.app.rag.api.dto.RetrievedChunkResponse;
import com.coderithm.app.rag.service.HybridRetrievalService;
import com.coderithm.app.rag.service.RagChatService;
import com.coderithm.app.rag.service.RateLimitService;
import com.coderithm.app.repo.service.RepoService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/repos/{id}")
public class RagController {

    private final RagChatService ragChatService;
    private final HybridRetrievalService hybridRetrievalService;
    private final RateLimitService rateLimitService;
    private final SensitiveDataSanitizer sanitizer;
    private final RepoService repoService;
    private final CodeChunkRepository codeChunkRepository;

    public RagController(RagChatService ragChatService,
                         HybridRetrievalService hybridRetrievalService,
                         RateLimitService rateLimitService,
                         SensitiveDataSanitizer sanitizer,
                         RepoService repoService,
                         CodeChunkRepository codeChunkRepository) {
        this.ragChatService = ragChatService;
        this.hybridRetrievalService = hybridRetrievalService;
        this.rateLimitService = rateLimitService;
        this.sanitizer = sanitizer;
        this.repoService = repoService;
        this.codeChunkRepository = codeChunkRepository;
    }

    @PostMapping("/chat")
    public RagChatResponse chat(@PathVariable("id") UUID repoId,
                                @Valid @RequestBody RagChatRequest request,
                                @AuthenticationPrincipal AuthenticatedUser currentUser) {
        return ragChatService.chat(repoId, currentUser.userId(), request);
    }

    @PostMapping("/search")
    public List<RetrievedChunkResponse> search(@PathVariable("id") UUID repoId,
                                               @Valid @RequestBody HybridSearchRequest request,
                                               @AuthenticationPrincipal AuthenticatedUser currentUser) {
        rateLimitService.checkRateLimit(currentUser.userId());
        return hybridRetrievalService.retrieve(
                        repoId,
                        currentUser.userId(),
                        request.query(),
                        request.language(),
                        request.filePathPrefix(),
                        request.topK())
                .stream()
                .map(chunk -> RetrievedChunkResponse.fromSanitized(chunk, sanitizer.sanitizeOutputText(chunk.content())))
                .toList();
    }

    @GetMapping("/conversations")
    public List<ConversationSummaryResponse> listConversations(
            @PathVariable("id") UUID repoId,
            @AuthenticationPrincipal AuthenticatedUser currentUser) {
        return ragChatService.listConversations(repoId, currentUser.userId());
    }

    @GetMapping("/conversations/{conversationId}")
    public ConversationDetailResponse getConversation(
            @PathVariable("id") UUID repoId,
            @PathVariable("conversationId") UUID conversationId,
            @AuthenticationPrincipal AuthenticatedUser currentUser) {
        return ragChatService.getConversation(repoId, conversationId, currentUser.userId());
    }

    @GetMapping("/chunks/{chunkId}")
    public RetrievedChunkResponse getChunk(
            @PathVariable("id") UUID repoId,
            @PathVariable("chunkId") UUID chunkId,
            @AuthenticationPrincipal AuthenticatedUser currentUser) {
        repoService.getOwnedRepoEntity(repoId, currentUser.userId());
        CodeChunk chunk = codeChunkRepository.findByIdAndRepoId(chunkId, repoId)
                .orElseThrow(() -> new ResourceNotFoundException("Code chunk not found: " + chunkId));
        return new RetrievedChunkResponse(
                chunk.getId(),
                chunk.getFilePath(),
                chunk.getLanguage(),
                chunk.getStartLine(),
                chunk.getEndLine(),
                chunk.getCommitSha(),
                sanitizer.sanitizeOutputText(chunk.getContent()),
                null,
                null,
                null,
                null,
                0.0
        );
    }
}
