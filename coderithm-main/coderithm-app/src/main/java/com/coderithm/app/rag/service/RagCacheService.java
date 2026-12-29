package com.coderithm.app.rag.service;

import com.coderithm.app.common.util.Sha256Util;
import com.coderithm.app.observability.CoderithmMetrics;
import com.coderithm.app.rag.config.RagCacheProperties;
import com.coderithm.app.rag.domain.Citation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class RagCacheService {

    private static final Logger log = LoggerFactory.getLogger(RagCacheService.class);
    private static final String ENTRY_PREFIX = "coderithm:rag:qcache:entry:";
    private static final String REPO_INDEX_PREFIX = "coderithm:rag:qcache:repo:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final RagCacheProperties properties;
    private final CoderithmMetrics metrics;

    public RagCacheService(StringRedisTemplate redisTemplate,
                           ObjectMapper objectMapper,
                           RagCacheProperties properties) {
        this(redisTemplate, objectMapper, properties, new CoderithmMetrics());
    }

    @Autowired
    public RagCacheService(StringRedisTemplate redisTemplate,
                           ObjectMapper objectMapper,
                           RagCacheProperties properties,
                           CoderithmMetrics metrics) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.metrics = metrics;
    }

    public Optional<CachedRagAnswer> getExactCachedAnswer(UUID repoId, String question) {
        if (!properties.enabled() || repoId == null || question == null || question.isBlank()) {
            return Optional.empty();
        }
        String entryKey = buildEntryKey(repoId, question);
        try {
            String raw = redisTemplate.opsForValue().get(entryKey);
            if (raw == null || raw.isBlank()) {
                metrics.recordCacheMiss();
                return Optional.empty();
            }
            CachedRagAnswer answer = objectMapper.readValue(raw, CachedRagAnswer.class);
            metrics.recordCacheHit();
            return Optional.of(answer);
        } catch (Exception ex) {
            log.warn("Failed to read RAG exact cache for repo {}: {}", repoId, ex.getMessage());
            metrics.recordCacheMiss();
            return Optional.empty();
        }
    }

    public void putExactCachedAnswer(UUID repoId, String question, CachedRagAnswer answer) {
        if (!properties.enabled()
                || repoId == null
                || question == null
                || question.isBlank()
                || answer == null
                || !answer.sufficientContext()) {
            return;
        }
        String entryKey = buildEntryKey(repoId, question);
        String indexKey = buildRepoIndexKey(repoId);
        Duration ttl = Duration.ofSeconds(properties.ttlSeconds());
        try {
            String json = objectMapper.writeValueAsString(answer);
            redisTemplate.opsForValue().set(entryKey, json, ttl);
            redisTemplate.opsForSet().add(indexKey, entryKey);
            redisTemplate.expire(indexKey, ttl);
        } catch (JsonProcessingException ex) {
            log.warn("Failed to serialize cached RAG answer for repo {}: {}", repoId, ex.getMessage());
        } catch (Exception ex) {
            log.warn("Failed to write RAG exact cache for repo {}: {}", repoId, ex.getMessage());
        }
    }

    public void invalidateRepoCache(UUID repoId) {
        if (repoId == null) {
            return;
        }
        String indexKey = buildRepoIndexKey(repoId);
        try {
            Set<String> trackedKeys = redisTemplate.opsForSet().members(indexKey);
            List<String> keysToDelete = new ArrayList<>();
            if (trackedKeys != null && !trackedKeys.isEmpty()) {
                keysToDelete.addAll(trackedKeys);
            }
            keysToDelete.add(indexKey);
            redisTemplate.delete(keysToDelete);
        } catch (Exception ex) {
            log.warn("Failed to invalidate RAG cache for repo {}: {}", repoId, ex.getMessage());
        }
    }

    public String computeExactCacheHash(UUID repoId, String question) {
        return Sha256Util.sha256Hex(repoId + ":" + normalizeQuestion(question));
    }

    public String normalizeQuestion(String question) {
        if (question == null) {
            return "";
        }
        return question.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    String buildEntryKey(UUID repoId, String question) {
        return ENTRY_PREFIX + repoId + ":" + computeExactCacheHash(repoId, question);
    }

    private String buildRepoIndexKey(UUID repoId) {
        return REPO_INDEX_PREFIX + repoId;
    }

    public record CachedRagAnswer(
            String answer,
            boolean sufficientContext,
            List<Citation> citations,
            Instant cachedAt
    ) {
    }
}
