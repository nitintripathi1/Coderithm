package com.coderithm.app.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Central Micrometer registry wrapper emitting Prometheus-compatible observability
 * metrics for RAG retrieval, LLM calls, embeddings, token consumption, cache hit ratio,
 * ingestion failures, MCP tool calls, and rate-limit rejections.
 */
@Component
public class CoderithmMetrics {

    private final MeterRegistry meterRegistry;
    private final AtomicLong cacheHits = new AtomicLong(0);
    private final AtomicLong cacheMisses = new AtomicLong(0);
    private final Counter cacheHitsCounter;
    private final Counter cacheMissesCounter;

    public CoderithmMetrics() {
        this(new SimpleMeterRegistry());
    }

    @Autowired
    public CoderithmMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.cacheHitsCounter = Counter.builder("coderithm.rag.cache.hits")
                .description("Number of RAG exact-question cache hits")
                .register(meterRegistry);
        this.cacheMissesCounter = Counter.builder("coderithm.rag.cache.misses")
                .description("Number of RAG exact-question cache misses")
                .register(meterRegistry);

        Gauge.builder("coderithm.rag.cache.hit_ratio", this, CoderithmMetrics::computeCacheHitRatio)
                .description("Ratio of RAG exact-question cache hits to total lookups")
                .register(meterRegistry);
    }

    public void recordRetrievalLatency(long durationNanos, String strategy) {
        Timer.builder("coderithm.rag.retrieval.latency")
                .description("Latency of codebase retrieval queries")
                .tag("strategy", safeTag(strategy))
                .register(meterRegistry)
                .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }

    public void recordLlmLatency(long durationNanos, String mode, boolean success) {
        Timer.builder("coderithm.llm.latency")
                .description("Latency of Groq chat completion invocations")
                .tag("mode", safeTag(mode))
                .tag("outcome", success ? "success" : "error")
                .register(meterRegistry)
                .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }

    public void recordEmbeddingLatency(long durationNanos, int documentCount, boolean success) {
        Timer.builder("coderithm.embedding.latency")
                .description("Latency of embedding generation requests")
                .tag("outcome", success ? "success" : "error")
                .register(meterRegistry)
                .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }

    public void recordLlmTokens(long promptTokens, long completionTokens, String mode) {
        if (promptTokens > 0) {
            Counter.builder("coderithm.llm.tokens")
                    .description("Estimated or provider-reported LLM token consumption")
                    .tag("type", "prompt")
                    .tag("mode", safeTag(mode))
                    .register(meterRegistry)
                    .increment(promptTokens);
        }
        if (completionTokens > 0) {
            Counter.builder("coderithm.llm.tokens")
                    .description("Estimated or provider-reported LLM token consumption")
                    .tag("type", "completion")
                    .tag("mode", safeTag(mode))
                    .register(meterRegistry)
                    .increment(completionTokens);
        }
    }

    public void recordEmbeddingTokens(long estimatedTokens) {
        if (estimatedTokens > 0) {
            Counter.builder("coderithm.embedding.tokens")
                    .description("Estimated tokens submitted for vector embeddings")
                    .register(meterRegistry)
                    .increment(estimatedTokens);
        }
    }

    public void recordCacheHit() {
        cacheHits.incrementAndGet();
        cacheHitsCounter.increment();
    }

    public void recordCacheMiss() {
        cacheMisses.incrementAndGet();
        cacheMissesCounter.increment();
    }

    public double computeCacheHitRatio() {
        long hits = cacheHits.get();
        long total = hits + cacheMisses.get();
        return total == 0L ? 0.0 : (double) hits / (double) total;
    }

    public void recordIngestionCompleted() {
        Counter.builder("coderithm.ingestion.jobs")
                .description("Repository ingestion jobs completed by outcome")
                .tag("status", "completed")
                .register(meterRegistry)
                .increment();
    }

    public void recordIngestionFailure(String reason) {
        Counter.builder("coderithm.ingestion.jobs")
                .description("Repository ingestion jobs completed by outcome")
                .tag("status", "failed")
                .register(meterRegistry)
                .increment();
        Counter.builder("coderithm.ingestion.failures")
                .description("Count of repository ingestion failures by reason")
                .tag("reason", safeTag(reason))
                .register(meterRegistry)
                .increment();
    }

    public void recordMcpToolExecution(String toolName, String actionType, String outcome, long durationNanos) {
        Counter.builder("coderithm.mcp.tool.executions")
                .description("Count of MCP tool executions")
                .tag("tool", safeTag(toolName))
                .tag("action_type", safeTag(actionType))
                .tag("outcome", safeTag(outcome))
                .register(meterRegistry)
                .increment();
        Timer.builder("coderithm.mcp.tool.latency")
                .description("Duration of MCP tool executions")
                .tag("tool", safeTag(toolName))
                .tag("outcome", safeTag(outcome))
                .register(meterRegistry)
                .record(Math.max(0L, durationNanos), TimeUnit.NANOSECONDS);
    }

    public void recordRateLimitRejection(String scope) {
        Counter.builder("coderithm.rate_limit.rejections")
                .description("Number of requests rejected by Redis/Bucket4j rate limiters")
                .tag("scope", safeTag(scope))
                .register(meterRegistry)
                .increment();
    }

    public static long estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0L;
        }
        return Math.max(1L, (text.trim().length() + 3L) / 4L);
    }

    private String safeTag(String raw) {
        if (raw == null || raw.isBlank()) {
            return "unknown";
        }
        return raw.trim().toLowerCase().replaceAll("[^a-z0-9_.-]", "_");
    }
}
