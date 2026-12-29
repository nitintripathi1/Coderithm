package com.coderithm.app.rag.service;

import com.coderithm.app.common.event.RepositoryCacheInvalidationEvent;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class RagCacheInvalidationListener {

    private final RagCacheService ragCacheService;
    private final RedisConversationMemoryService memoryService;

    public RagCacheInvalidationListener(RagCacheService ragCacheService,
                                        RedisConversationMemoryService memoryService) {
        this.ragCacheService = ragCacheService;
        this.memoryService = memoryService;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRepositoryCacheInvalidation(RepositoryCacheInvalidationEvent event) {
        if (event == null || event.repoId() == null) {
            return;
        }
        ragCacheService.invalidateRepoCache(event.repoId());
        if (event.reason() == RepositoryCacheInvalidationEvent.Reason.DELETED) {
            memoryService.invalidateRepoMemory(event.repoId());
        }
    }
}
