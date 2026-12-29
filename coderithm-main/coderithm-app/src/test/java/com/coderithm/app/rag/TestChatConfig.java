package com.coderithm.app.rag;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

@TestConfiguration
public class TestChatConfig {

    @Bean
    @Primary
    public DeterministicTestChatModel testChatModel() {
        return new DeterministicTestChatModel();
    }
}
