package com.coderithm.app.rag.service;

import com.coderithm.app.common.exception.ResourceNotFoundException;
import com.coderithm.app.common.security.PromptInjectionGuard;
import com.coderithm.app.common.security.SensitiveDataSanitizer;
import com.coderithm.app.observability.CoderithmMetrics;
import com.coderithm.app.rag.api.dto.ChatMessageResponse;
import com.coderithm.app.rag.api.dto.ChatRequest;
import com.coderithm.app.rag.api.dto.CitationResponse;
import com.coderithm.app.rag.api.dto.ConversationDetailResponse;
import com.coderithm.app.rag.api.dto.ConversationSummaryResponse;
import com.coderithm.app.rag.api.dto.RagChatRequest;
import com.coderithm.app.rag.api.dto.RagChatResponse;
import com.coderithm.app.rag.api.dto.RetrievedChunkResponse;
import com.coderithm.app.rag.config.RagProperties;
import com.coderithm.app.rag.config.RagStreamingProperties;
import com.coderithm.app.rag.domain.ChatConversation;
import com.coderithm.app.rag.domain.ChatMessage;
import com.coderithm.app.rag.domain.ChatMessageRole;
import com.coderithm.app.rag.domain.Citation;
import com.coderithm.app.rag.domain.RetrievedChunk;
import com.coderithm.app.rag.repository.ChatConversationRepository;
import com.coderithm.app.rag.repository.ChatMessageRepository;
import com.coderithm.app.repo.service.RepoService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.Disposable;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Service
public class RagChatService {

    private static final Logger log = LoggerFactory.getLogger(RagChatService.class);
    private static final int MAX_TITLE_LENGTH = 120;
    private static final int CACHED_TOKEN_SLICE_SIZE = 24;

    private final RepoService repoService;
    private final HybridRetrievalService hybridRetrievalService;
    private final ChatConversationRepository conversationRepository;
    private final ChatMessageRepository messageRepository;
    private final RagPromptBuilder promptBuilder;
    private final GroqChatService groqChatService;
    private final CitationResolver citationResolver;
    private final RagCacheService ragCacheService;
    private final RedisConversationMemoryService memoryService;
    private final RateLimitService rateLimitService;
    private final RagProperties ragProperties;
    private final RagStreamingProperties streamingProperties;
    private final TransactionTemplate transactionTemplate;
    private final PromptInjectionGuard promptInjectionGuard;
    private final SensitiveDataSanitizer sanitizer;
    private final ExecutorService streamingExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public RagChatService(RepoService repoService,
                          HybridRetrievalService hybridRetrievalService,
                          ChatConversationRepository conversationRepository,
                          ChatMessageRepository messageRepository,
                          RagPromptBuilder promptBuilder,
                          GroqChatService groqChatService,
                          CitationResolver citationResolver,
                          RagCacheService ragCacheService,
                          RedisConversationMemoryService memoryService,
                          RateLimitService rateLimitService,
                          RagProperties ragProperties,
                          RagStreamingProperties streamingProperties,
                          TransactionTemplate transactionTemplate,
                          PromptInjectionGuard promptInjectionGuard,
                          SensitiveDataSanitizer sanitizer) {
        this.repoService = repoService;
        this.hybridRetrievalService = hybridRetrievalService;
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.promptBuilder = promptBuilder;
        this.groqChatService = groqChatService;
        this.citationResolver = citationResolver;
        this.ragCacheService = ragCacheService;
        this.memoryService = memoryService;
        this.rateLimitService = rateLimitService;
        this.ragProperties = ragProperties;
        this.streamingProperties = streamingProperties;
        this.transactionTemplate = transactionTemplate;
        this.promptInjectionGuard = promptInjectionGuard;
        this.sanitizer = sanitizer;
    }

    @PreDestroy
    void shutdownExecutor() {
        streamingExecutor.shutdownNow();
    }

    public RagChatResponse chat(UUID repoId, UUID currentUserId, RagChatRequest request) {
        long startNanos = System.nanoTime();
        rateLimitService.checkRateLimit(currentUserId);
        repoService.getOwnedRepoEntity(repoId, currentUserId);

        String trimmedQuestion = promptInjectionGuard.validateUserPrompt(request.question());
        ConversationContext context = prepareConversationContext(repoId, currentUserId, request.conversationId());

        boolean cacheEligible = isCacheEligible(request.conversationId(), request.language(), request.filePathPrefix());
        if (cacheEligible) {
            Optional<RagCacheService.CachedRagAnswer> cached = ragCacheService.getExactCachedAnswer(repoId, trimmedQuestion);
            if (cached.isPresent()) {
                RagCacheService.CachedRagAnswer hit = cached.get();
                CitationResolver.ResolvedAnswer resolved = new CitationResolver.ResolvedAnswer(
                        hit.answer(),
                        hit.sufficientContext(),
                        hit.citations());
                PersistedTurn persisted = persistTurn(repoId, currentUserId, context.conversationId(), trimmedQuestion, resolved);
                long latencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
                long promptTok = CoderithmMetrics.estimateTokens(trimmedQuestion);
                long completionTok = CoderithmMetrics.estimateTokens(resolved.answer());
                return toRagChatResponse(persisted, resolved, List.of(),
                        new RagChatResponse.DebugMetrics("RAG_CACHE", true, latencyMs, promptTok, completionTok, promptTok + completionTok));
            }
        }

        List<RetrievedChunk> retrievedChunks = hybridRetrievalService.retrieve(
                repoId,
                currentUserId,
                trimmedQuestion,
                request.language(),
                request.filePathPrefix());

        CitationResolver.ResolvedAnswer resolved;
        long promptTok = CoderithmMetrics.estimateTokens(trimmedQuestion);
        if (retrievedChunks.isEmpty()) {
            resolved = new CitationResolver.ResolvedAnswer(
                    CitationResolver.INSUFFICIENT_CONTEXT_FALLBACK,
                    false,
                    List.of());
        } else {
            String systemPrompt = promptBuilder.buildSystemPrompt();
            String userPrompt = promptBuilder.buildUserPrompt(trimmedQuestion, retrievedChunks);
            promptTok = CoderithmMetrics.estimateTokens(systemPrompt) + CoderithmMetrics.estimateTokens(userPrompt);
            String rawOutput = groqChatService.complete(systemPrompt, context.historyMessages(), userPrompt);
            CitationResolver.ResolvedAnswer unmasked = citationResolver.resolve(rawOutput, retrievedChunks);
            resolved = new CitationResolver.ResolvedAnswer(
                    sanitizer.sanitizeOutputText(unmasked.answer()),
                    unmasked.sufficientContext(),
                    unmasked.citations());
            if (cacheEligible && resolved.sufficientContext()) {
                ragCacheService.putExactCachedAnswer(repoId, trimmedQuestion, new RagCacheService.CachedRagAnswer(
                        resolved.answer(),
                        true,
                        resolved.citations(),
                        Instant.now()));
            }
        }

        PersistedTurn persisted = persistTurn(repoId, currentUserId, context.conversationId(), trimmedQuestion, resolved);
        long latencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
        long completionTok = CoderithmMetrics.estimateTokens(resolved.answer());
        return toRagChatResponse(persisted, resolved, retrievedChunks,
                new RagChatResponse.DebugMetrics("HYBRID_RRF", false, latencyMs, promptTok, completionTok, promptTok + completionTok));
    }

    public SseEmitter streamChat(UUID currentUserId, ChatRequest request) {
        long startNanos = System.nanoTime();
        rateLimitService.checkRateLimit(currentUserId);

        UUID repoId = request.repoId();
        repoService.getOwnedRepoEntity(repoId, currentUserId);

        String trimmedQuestion = promptInjectionGuard.validateUserPrompt(request.question());
        ConversationContext context = prepareConversationContext(repoId, currentUserId, request.conversationId());
        boolean cacheEligible = isCacheEligible(request.conversationId(), request.language(), request.filePathPrefix());

        // Give the servlet container async timeout a buffer above the reactive stream timeout so provider timeouts
        // cleanly emit SSE `error` events instead of racing Tomcat's AsyncRequestTimeoutException.
        long emitterTimeoutMs = Math.max(streamingProperties.timeoutMillis() + 5_000L, 5_000L);
        SseEmitter emitter = new SseEmitter(emitterTimeoutMs);
        AtomicBoolean terminalEmitted = new AtomicBoolean(false);
        AtomicReference<Disposable> subscriptionRef = new AtomicReference<>();

        emitter.onCompletion(() -> cancelSubscription(subscriptionRef));
        emitter.onError(ex -> {
            terminalEmitted.set(true);
            cancelSubscription(subscriptionRef);
        });
        emitter.onTimeout(() -> {
            cancelSubscription(subscriptionRef);
            emitErrorAndComplete(emitter, terminalEmitted, "Chat streaming timed out");
        });

        streamingExecutor.execute(() -> {
            try {
                if (cacheEligible) {
                    Optional<RagCacheService.CachedRagAnswer> cached =
                            ragCacheService.getExactCachedAnswer(repoId, trimmedQuestion);
                    if (cached.isPresent()) {
                        RagCacheService.CachedRagAnswer hit = cached.get();
                        CitationResolver.ResolvedAnswer resolved = new CitationResolver.ResolvedAnswer(
                                hit.answer(),
                                hit.sufficientContext(),
                                hit.citations());
                        emitIncrementalText(emitter, hit.answer(), terminalEmitted);
                        PersistedTurn persisted = persistTurn(
                                repoId, currentUserId, context.conversationId(), trimmedQuestion, resolved);
                        long cacheLatencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
                        long pTok = CoderithmMetrics.estimateTokens(trimmedQuestion);
                        long cTok = CoderithmMetrics.estimateTokens(hit.answer());
                        emitCompletionEvents(emitter, terminalEmitted, persisted, resolved, List.of(),
                                true, "RAG_CACHE", cacheLatencyMs, pTok, cTok);
                        return;
                    }
                }

                List<RetrievedChunk> retrievedChunks = hybridRetrievalService.retrieve(
                        repoId,
                        currentUserId,
                        trimmedQuestion,
                        request.language(),
                        request.filePathPrefix());

                if (retrievedChunks.isEmpty()) {
                    CitationResolver.ResolvedAnswer resolved = new CitationResolver.ResolvedAnswer(
                            CitationResolver.INSUFFICIENT_CONTEXT_FALLBACK,
                            false,
                            List.of());
                    emitIncrementalText(emitter, resolved.answer(), terminalEmitted);
                    PersistedTurn persisted = persistTurn(
                            repoId, currentUserId, context.conversationId(), trimmedQuestion, resolved);
                    long noMatchLatencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
                    emitCompletionEvents(emitter, terminalEmitted, persisted, resolved, List.of(),
                            false, "HYBRID_RRF", noMatchLatencyMs,
                            CoderithmMetrics.estimateTokens(trimmedQuestion),
                            CoderithmMetrics.estimateTokens(resolved.answer()));
                    return;
                }

                String systemPrompt = promptBuilder.buildStreamingSystemPrompt();
                String userPrompt = promptBuilder.buildStreamingUserPrompt(trimmedQuestion, retrievedChunks);
                long promptTok = CoderithmMetrics.estimateTokens(systemPrompt) + CoderithmMetrics.estimateTokens(userPrompt);
                StreamingResponseExtractor extractor = new StreamingResponseExtractor(token -> {
                    if (!terminalEmitted.get()) {
                        sendSseEvent(emitter, "token", new SseTokenPayload(sanitizer.sanitizeStreamDelta(token)));
                    }
                });

                Disposable subscription = groqChatService.stream(systemPrompt, context.historyMessages(), userPrompt)
                        .subscribe(
                                extractor::accept,
                                err -> {
                                    String safeMessage = err instanceof ChatProviderException
                                            ? sanitizer.sanitizeErrorMessage(err.getMessage())
                                            : "Chat streaming failed";
                                    emitErrorAndComplete(emitter, terminalEmitted, safeMessage);
                                },
                                () -> {
                                    if (terminalEmitted.get()) {
                                        return;
                                    }
                                    try {
                                        StreamingResponseExtractor.ExtractedResult extracted = extractor.finish();
                                        CitationResolver.ResolvedAnswer unmasked = citationResolver.resolveStreaming(
                                                extracted.answer(),
                                                extracted.metadataJson(),
                                                retrievedChunks);
                                        CitationResolver.ResolvedAnswer resolved = new CitationResolver.ResolvedAnswer(
                                                sanitizer.sanitizeOutputText(unmasked.answer()),
                                                unmasked.sufficientContext(),
                                                unmasked.citations());
                                        if (cacheEligible && resolved.sufficientContext()) {
                                            ragCacheService.putExactCachedAnswer(
                                                    repoId,
                                                    trimmedQuestion,
                                                    new RagCacheService.CachedRagAnswer(
                                                            resolved.answer(),
                                                            true,
                                                            resolved.citations(),
                                                            Instant.now()));
                                        }
                                        PersistedTurn persisted = persistTurn(
                                                repoId, currentUserId, context.conversationId(), trimmedQuestion, resolved);
                                        long latencyMs = Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
                                        long completionTok = CoderithmMetrics.estimateTokens(resolved.answer());
                                        emitCompletionEvents(emitter, terminalEmitted, persisted, resolved, retrievedChunks,
                                                false, "HYBRID_RRF", latencyMs, promptTok, completionTok);
                                    } catch (Exception ex) {
                                        log.warn("Failed finalizing streamed response for repo {}: {}", repoId, ex.getMessage());
                                        emitErrorAndComplete(emitter, terminalEmitted, "Failed to finalize streamed response");
                                    }
                                });
                subscriptionRef.set(subscription);
                if (terminalEmitted.get()) {
                    subscription.dispose();
                }
            } catch (Exception ex) {
                log.warn("Failed starting SSE stream for repo {}: {}", repoId, ex.getMessage());
                String safeMessage = ex.getMessage() != null ? ex.getMessage() : "Chat streaming failed";
                emitErrorAndComplete(emitter, terminalEmitted, safeMessage);
            }
        });

        return emitter;
    }

    @Transactional(readOnly = true)
    public List<ConversationSummaryResponse> listConversations(UUID repoId, UUID currentUserId) {
        repoService.getOwnedRepoEntity(repoId, currentUserId);
        return conversationRepository.findByUserIdAndRepoIdOrderByUpdatedAtDesc(currentUserId, repoId)
                .stream()
                .map(ConversationSummaryResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public ConversationDetailResponse getConversation(UUID repoId, UUID conversationId, UUID currentUserId) {
        repoService.getOwnedRepoEntity(repoId, currentUserId);
        ChatConversation conversation = conversationRepository
                .findByIdAndRepoIdAndUserId(conversationId, repoId, currentUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found: " + conversationId));

        List<ChatMessageResponse> messages = messageRepository
                .findByConversationIdOrderByCreatedAtAsc(conversation.getId())
                .stream()
                .map(ChatMessageResponse::from)
                .toList();

        return new ConversationDetailResponse(
                conversation.getId(),
                conversation.getRepoId(),
                conversation.getTitle(),
                conversation.getCreatedAt(),
                conversation.getUpdatedAt(),
                messages);
    }

    private ConversationContext prepareConversationContext(UUID repoId, UUID currentUserId, UUID conversationId) {
        if (conversationId == null) {
            return new ConversationContext(null, List.of());
        }

        boolean ownedExists = transactionTemplate.execute(status -> conversationRepository
                .findByIdAndRepoIdAndUserId(conversationId, repoId, currentUserId)
                .isPresent());
        if (!ownedExists) {
            throw new ResourceNotFoundException("Conversation not found: " + conversationId);
        }

        Optional<List<RedisConversationMemoryService.MemoryTurn>> cachedMemory =
                memoryService.getRecentTurns(currentUserId, repoId, conversationId);
        if (cachedMemory.isPresent()) {
            return new ConversationContext(conversationId, toSpringAiMessages(cachedMemory.get()));
        }

        List<RedisConversationMemoryService.MemoryTurn> dbTurns = transactionTemplate.execute(status -> {
            List<ChatMessage> recentDescending = messageRepository.findByConversationIdOrderByCreatedAtDesc(
                    conversationId,
                    PageRequest.of(0, ragProperties.maxHistoryMessages()));
            List<ChatMessage> chronological = new ArrayList<>(recentDescending);
            Collections.reverse(chronological);
            return chronological.stream()
                    .map(msg -> new RedisConversationMemoryService.MemoryTurn(msg.getRole(), msg.getContent()))
                    .toList();
        });
        List<RedisConversationMemoryService.MemoryTurn> safeTurns = dbTurns == null ? List.of() : dbTurns;
        memoryService.saveRecentTurns(currentUserId, repoId, conversationId, safeTurns);
        return new ConversationContext(conversationId, toSpringAiMessages(safeTurns));
    }

    private PersistedTurn persistTurn(UUID repoId,
                                      UUID currentUserId,
                                      UUID existingConversationId,
                                      String question,
                                      CitationResolver.ResolvedAnswer resolved) {
        PersistedTurn persisted = transactionTemplate.execute(status -> {
            ChatConversation conversation;
            if (existingConversationId == null) {
                conversation = conversationRepository.save(
                        new ChatConversation(repoId, currentUserId, deriveTitle(question)));
            } else {
                conversation = conversationRepository
                        .findByIdAndRepoIdAndUserId(existingConversationId, repoId, currentUserId)
                        .orElseThrow(() -> new ResourceNotFoundException(
                                "Conversation not found: " + existingConversationId));
                conversation.touch();
                conversation = conversationRepository.save(conversation);
            }

            messageRepository.save(new ChatMessage(
                    conversation.getId(),
                    ChatMessageRole.USER,
                    question,
                    List.of()));

            ChatMessage assistantMessage = messageRepository.save(new ChatMessage(
                    conversation.getId(),
                    ChatMessageRole.ASSISTANT,
                    resolved.answer(),
                    resolved.citations()));

            return new PersistedTurn(conversation.getId(), assistantMessage);
        });

        if (persisted != null) {
            memoryService.appendTurn(currentUserId, repoId, persisted.conversationId(), question, resolved.answer());
        }
        return persisted;
    }

    private RagChatResponse toRagChatResponse(PersistedTurn persisted,
                                              CitationResolver.ResolvedAnswer resolved,
                                              List<RetrievedChunk> retrievedChunks,
                                              RagChatResponse.DebugMetrics metrics) {
        List<CitationResponse> citations = resolved.citations().stream()
                .map(CitationResponse::from)
                .toList();
        List<RetrievedChunkResponse> retrievedResponses = retrievedChunks.stream()
                .map(chunk -> RetrievedChunkResponse.fromSanitized(chunk, sanitizer.sanitizeOutputText(chunk.content())))
                .toList();

        return new RagChatResponse(
                persisted.conversationId(),
                persisted.assistantMessage().getId(),
                resolved.answer(),
                resolved.sufficientContext(),
                citations,
                retrievedResponses,
                persisted.assistantMessage().getCreatedAt(),
                metrics);
    }

    private boolean isCacheEligible(UUID conversationId, String language, String filePathPrefix) {
        return conversationId == null
                && (language == null || language.isBlank())
                && (filePathPrefix == null || filePathPrefix.isBlank());
    }

    private List<Message> toSpringAiMessages(List<RedisConversationMemoryService.MemoryTurn> turns) {
        return turns.stream()
                .map(turn -> turn.role() == ChatMessageRole.USER
                        ? (Message) new UserMessage(turn.content())
                        : (Message) new AssistantMessage(turn.content()))
                .toList();
    }

    private void emitIncrementalText(SseEmitter emitter, String fullText, AtomicBoolean terminalEmitted) {
        if (fullText == null || fullText.isEmpty()) {
            return;
        }
        int start = 0;
        while (start < fullText.length() && !terminalEmitted.get()) {
            int end = Math.min(fullText.length(), start + CACHED_TOKEN_SLICE_SIZE);
            if (end < fullText.length()) {
                int spaceIdx = fullText.lastIndexOf(' ', end);
                if (spaceIdx > start) {
                    end = spaceIdx + 1;
                }
            }
            sendSseEvent(emitter, "token", new SseTokenPayload(fullText.substring(start, end)));
            start = end;
        }
    }

    private void emitCompletionEvents(SseEmitter emitter,
                                      AtomicBoolean terminalEmitted,
                                      PersistedTurn persisted,
                                      CitationResolver.ResolvedAnswer resolved,
                                      List<RetrievedChunk> retrievedChunks,
                                      boolean cached,
                                      String retrievalStrategy,
                                      long latencyMs,
                                      long promptTokens,
                                      long completionTokens) {
        if (!terminalEmitted.compareAndSet(false, true)) {
            return;
        }
        List<CitationResponse> citations = resolved.citations().stream()
                .map(CitationResponse::from)
                .toList();
        List<RetrievedChunkResponse> sanitizedChunks = retrievedChunks.stream()
                .map(chunk -> RetrievedChunkResponse.fromSanitized(chunk, sanitizer.sanitizeOutputText(chunk.content())))
                .toList();
        sendSseEvent(emitter, "citations", new SseCitationsPayload(
                persisted.conversationId(),
                persisted.assistantMessage().getId(),
                resolved.sufficientContext(),
                citations,
                sanitizedChunks));
        sendSseEvent(emitter, "done", new SseDonePayload(
                persisted.conversationId(),
                persisted.assistantMessage().getId(),
                cached,
                resolved.sufficientContext(),
                retrievalStrategy,
                latencyMs,
                promptTokens,
                completionTokens,
                promptTokens + completionTokens));
        emitter.complete();
    }

    private void emitErrorAndComplete(SseEmitter emitter, AtomicBoolean terminalEmitted, String message) {
        if (!terminalEmitted.compareAndSet(false, true)) {
            return;
        }
        sendSseEvent(emitter, "error", new SseErrorPayload(sanitizer.sanitizeErrorMessage(message)));
        emitter.complete();
    }

    private void sendSseEvent(SseEmitter emitter, String eventName, Object payload) {
        try {
            emitter.send(SseEmitter.event()
                    .name(eventName)
                    .data(payload, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException ignored) {
            // Client disconnected or emitter already completed.
        }
    }

    private void cancelSubscription(AtomicReference<Disposable> ref) {
        Disposable sub = ref.getAndSet(null);
        if (sub != null && !sub.isDisposed()) {
            sub.dispose();
        }
    }

    private String deriveTitle(String question) {
        String singleLine = question.replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= MAX_TITLE_LENGTH) {
            return singleLine;
        }
        return singleLine.substring(0, MAX_TITLE_LENGTH - 3) + "...";
    }

    private record ConversationContext(UUID conversationId, List<Message> historyMessages) {
    }

    private record PersistedTurn(UUID conversationId, ChatMessage assistantMessage) {
    }

    public record SseTokenPayload(String text) {
    }

    public record SseCitationsPayload(
            UUID conversationId,
            UUID messageId,
            boolean sufficientContext,
            List<CitationResponse> citations,
            List<RetrievedChunkResponse> retrievedChunks
    ) {
    }

    public record SseDonePayload(
            UUID conversationId,
            UUID messageId,
            boolean cached,
            boolean sufficientContext,
            String retrievalStrategy,
            long latencyMs,
            long promptTokens,
            long completionTokens,
            long totalTokens
    ) {
    }

    public record SseErrorPayload(String message) {
    }
}
