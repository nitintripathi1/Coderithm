package com.coderithm.app.rag.service;

import com.coderithm.app.auth.security.AuthRateLimitProperties;
import com.coderithm.app.common.exception.RateLimitExceededException;
import com.coderithm.app.observability.CoderithmMetrics;
import com.coderithm.app.rag.config.RagRateLimitProperties;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
public class RateLimitService {

    private static final String KEY_PREFIX = "coderithm:ratelimit:chat:";
    private static final String AUTH_KEY_PREFIX = "coderithm:ratelimit:auth:";

    private final ProxyManager<String> proxyManager;
    private final RagRateLimitProperties properties;
    private final AuthRateLimitProperties authRateLimitProperties;
    private final CoderithmMetrics metrics;

    public RateLimitService(ProxyManager<String> proxyManager, RagRateLimitProperties properties) {
        this(proxyManager, properties, new AuthRateLimitProperties(true, 30L, 30L, 60L), new CoderithmMetrics());
    }

    public RateLimitService(ProxyManager<String> proxyManager,
                            RagRateLimitProperties properties,
                            AuthRateLimitProperties authRateLimitProperties) {
        this(proxyManager, properties, authRateLimitProperties, new CoderithmMetrics());
    }

    @Autowired
    public RateLimitService(ProxyManager<String> proxyManager,
                            RagRateLimitProperties properties,
                            AuthRateLimitProperties authRateLimitProperties,
                            CoderithmMetrics metrics) {
        this.proxyManager = proxyManager;
        this.properties = properties;
        this.authRateLimitProperties = authRateLimitProperties;
        this.metrics = metrics;
    }

    public void checkRateLimit(UUID userId) {
        if (!properties.enabled() || userId == null) {
            return;
        }
        String key = buildBucketKey(userId);
        consumeOrThrow(
                key,
                "chat",
                properties.capacity(),
                properties.refillTokens(),
                properties.refillPeriodSeconds(),
                "Rate limit exceeded for requests. Please retry after ");
    }

    public void checkAuthRateLimit(String clientKey, String action) {
        if (!authRateLimitProperties.enabled() || clientKey == null || clientKey.isBlank()) {
            return;
        }
        String sanitizedAction = action == null ? "auth" : action;
        String key = AUTH_KEY_PREFIX
                + sanitizedAction + ":" + clientKey
                + ":" + authRateLimitProperties.capacity()
                + ":" + authRateLimitProperties.refillTokens()
                + ":" + authRateLimitProperties.refillPeriodSeconds();
        consumeOrThrow(
                key,
                "auth",
                authRateLimitProperties.capacity(),
                authRateLimitProperties.refillTokens(),
                authRateLimitProperties.refillPeriodSeconds(),
                "Too many authentication attempts. Please retry after ");
    }

    private void consumeOrThrow(String key,
                                String scope,
                                long capacity,
                                long refillTokens,
                                long refillPeriodSeconds,
                                String messagePrefix) {
        BucketConfiguration config = BucketConfiguration.builder()
                .addLimit(Bandwidth.builder()
                        .capacity(capacity)
                        .refillGreedy(refillTokens, Duration.ofSeconds(refillPeriodSeconds))
                        .build())
                .build();

        Bucket bucket = proxyManager.builder().build(key, () -> config);
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            metrics.recordRateLimitRejection(scope);
            long waitSeconds = Math.max(1L,
                    TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()) + 1L);
            throw new RateLimitExceededException(
                    messagePrefix + waitSeconds + " seconds.",
                    waitSeconds);
        }
    }

    String buildBucketKey(UUID userId) {
        return KEY_PREFIX
                + userId
                + ":" + properties.capacity()
                + ":" + properties.refillTokens()
                + ":" + properties.refillPeriodSeconds();
    }
}
