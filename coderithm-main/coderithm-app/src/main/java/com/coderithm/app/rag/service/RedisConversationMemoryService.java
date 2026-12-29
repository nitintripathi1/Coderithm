package com.coderithm.app.rag.service;

import com.coderithm.app.rag.config.RagMemoryProperties;
import com.coderithm.app.rag.domain.ChatMessageRole;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class RedisConversationMemoryService {

    private static final Logger log = LoggerFactory.getLogger(RedisConversationMemoryService.class);
    private static final String MEMORY_KEY_PREFIX = "coderithm:rag:memory:";
    private static final String REPO_INDEX_PREFIX = "coderithm:rag:memory:repo:";
    private static final TypeReference<List<MemoryTurn>> TURN_LIST_TYPE = new TypeReference<>() {
    };

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final RagMemoryProperties properties;

    public RedisConversationMemoryService(StringRedisTemplate redisTemplate,
                                          ObjectMapper objectMapper,
                                          RagMemoryProperties properties) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public Optional<List<MemoryTurn>> getRecentTurns(UUID userId, UUID repoId, UUID conversationId) {
        if (userId == null || repoId == null || conversationId == null) {
            return Optional.empty();
        }
        String key = buildMemoryKey(userId, repoId, conversationId);
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            List<MemoryTurn> turns = objectMapper.readValue(raw, TURN_LIST_TYPE);
            return Optional.of(trimToMax(turns));
        } catch (Exception ex) {
            log.warn("Failed to read conversation memory key {}: {}", key, ex.getMessage());
            return Optional.empty();
        }
    }

    public void saveRecentTurns(UUID userId, UUID repoId, UUID conversationId, List<MemoryTurn> turns) {
        if (userId == null || repoId == null || conversationId == null || turns == null) {
            return;
        }
        String key = buildMemoryKey(userId, repoId, conversationId);
        String indexKey = buildRepoIndexKey(repoId);
        Duration ttl = Duration.ofSeconds(properties.ttlSeconds());
        try {
            List<MemoryTurn> bounded = trimToMax(turns);
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(bounded), ttl);
            redisTemplate.opsForSet().add(indexKey, key);
            redisTemplate.expire(indexKey, ttl);
        } catch (Exception ex) {
            log.warn("Failed to save conversation memory key {}: {}", key, ex.getMessage());
        }
    }

    public void appendTurn(UUID userId,
                           UUID repoId,
                           UUID conversationId,
                           String userQuestion,
                           String assistantAnswer) {
        List<MemoryTurn> current = new ArrayList<>(getRecentTurns(userId, repoId, conversationId).orElse(List.of()));
        current.add(new MemoryTurn(ChatMessageRole.USER, userQuestion));
        current.add(new MemoryTurn(ChatMessageRole.ASSISTANT, assistantAnswer));
        saveRecentTurns(userId, repoId, conversationId, current);
    }

    public void invalidateRepoMemory(UUID repoId) {
        if (repoId == null) {
            return;
        }
        String indexKey = buildRepoIndexKey(repoId);
        try {
            Set<String> keys = redisTemplate.opsForSet().members(indexKey);
            List<String> toDelete = new ArrayList<>();
            if (keys != null && !keys.isEmpty()) {
                toDelete.addAll(keys);
            }
            toDelete.add(indexKey);
            redisTemplate.delete(toDelete);
        } catch (Exception ex) {
            log.warn("Failed to invalidate conversation memory for repo {}: {}", repoId, ex.getMessage());
        }
    }

    String buildMemoryKey(UUID userId, UUID repoId, UUID conversationId) {
        return MEMORY_KEY_PREFIX + userId + ":" + repoId + ":" + conversationId;
    }

    private String buildRepoIndexKey(UUID repoId) {
        return REPO_INDEX_PREFIX + repoId;
    }

    private List<MemoryTurn> trimToMax(List<MemoryTurn> turns) {
        int max = properties.maxMessages();
        if (turns.size() <= max) {
            return List.copyOf(turns);
        }
        return List.copyOf(turns.subList(turns.size() - max, turns.size()));
    }

    public record MemoryTurn(ChatMessageRole role, String content) {
    }
}
