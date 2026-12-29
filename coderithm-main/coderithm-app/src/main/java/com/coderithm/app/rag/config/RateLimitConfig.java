package com.coderithm.app.rag.config;

import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.redis.lettuce.cas.LettuceBasedProxyManager;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import jakarta.annotation.PreDestroy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import java.time.Duration;

@Configuration
public class RateLimitConfig {

    private StatefulRedisConnection<String, byte[]> rateLimitConnection;

    @Bean
    public ProxyManager<String> rateLimitProxyManager(LettuceConnectionFactory connectionFactory,
                                                      RagRateLimitProperties rateLimitProperties) {
        if (!(connectionFactory.getRequiredNativeClient() instanceof RedisClient redisClient)) {
            throw new IllegalStateException("Rate limiter requires standalone Lettuce RedisClient");
        }
        this.rateLimitConnection = redisClient.connect(
                RedisCodec.of(StringCodec.UTF8, new ByteArrayCodec()));
        long expirationSeconds = Math.max(60L, rateLimitProperties.refillPeriodSeconds() * 2L);
        return LettuceBasedProxyManager.builderFor(this.rateLimitConnection)
                .withExpirationStrategy(
                        ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(
                                Duration.ofSeconds(expirationSeconds)))
                .build();
    }

    @PreDestroy
    void closeConnection() {
        if (rateLimitConnection != null && rateLimitConnection.isOpen()) {
            rateLimitConnection.close();
        }
    }
}
