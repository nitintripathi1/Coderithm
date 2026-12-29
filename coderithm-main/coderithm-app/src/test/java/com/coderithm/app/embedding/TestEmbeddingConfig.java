package com.coderithm.app.embedding;

import com.coderithm.app.embedding.config.GeminiEmbeddingProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration
public class TestEmbeddingConfig {

    @Bean
    @Primary
    public DeterministicTestEmbeddingModel testEmbeddingModel(GeminiEmbeddingProperties properties) {
        return new DeterministicTestEmbeddingModel(properties);
    }
}
