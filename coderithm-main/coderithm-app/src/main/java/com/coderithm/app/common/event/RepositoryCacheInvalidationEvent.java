package com.coderithm.app.common.event;

import java.util.UUID;

public record RepositoryCacheInvalidationEvent(UUID repoId, Reason reason) {

    public enum Reason {
        INGESTED_OR_REINDEXED,
        DELETED
    }
}
