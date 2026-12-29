package com.coderithm.app.rag.service;

import com.coderithm.app.common.util.Sha256Util;
import com.coderithm.app.rag.config.RagCacheProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RagCacheServiceTest {

    private final RagCacheService cacheService = new RagCacheService(
            null,
            new ObjectMapper(),
            new RagCacheProperties(true, 1800));

    @Test
    void computesDeterministicExactCacheKeyFromRepoIdAndNormalizedQuestion() {
        UUID repoA = UUID.fromString("11111111-1111-1111-1111-111111111111");
        UUID repoB = UUID.fromString("22222222-2222-2222-2222-222222222222");

        String hash1 = cacheService.computeExactCacheHash(repoA, "  How does  JwtFilter  WORK? \n");
        String hash2 = cacheService.computeExactCacheHash(repoA, "how does jwtfilter work?");
        String expected = Sha256Util.sha256Hex(repoA + ":how does jwtfilter work?");

        assertThat(hash1).isEqualTo(expected).isEqualTo(hash2);
        assertThat(cacheService.computeExactCacheHash(repoB, "how does jwtfilter work?"))
                .isNotEqualTo(hash1);
    }
}
