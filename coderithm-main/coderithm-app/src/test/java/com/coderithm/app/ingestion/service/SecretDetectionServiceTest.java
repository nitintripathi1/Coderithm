package com.coderithm.app.ingestion.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SecretDetectionServiceTest {

    private final SecretDetectionService service = new SecretDetectionService();

    @Test
    void detectsCommonSecretsWithSafeCategories() {
        assertDetected("AWS_ACCESS_KEY", "aws_key = AKIAIOSFODNN7EXAMPLE");
        assertDetected("GITHUB_TOKEN", "token = ghp_1234567890abcdef1234567890abcdef123456");
        assertDetected("GROQ_API_KEY", "GROQ_API_KEY=gsk_1234567890abcdefghijklmno");
        assertDetected("PRIVATE_KEY", "-----BEGIN RSA PRIVATE KEY-----\nMIIE...");
        assertDetected("DATABASE_CREDENTIAL_URI", "url=jdbc:postgresql://admin:Sup3rS3cret@db.internal:5432/prod");
        assertDetected("HARDCODED_SECRET", "api_key = \"my_real_production_secret_987654\"");
    }

    @Test
    void allowsCleanCodeAndObviousPlaceholders() {
        assertClean("public class Hello { public String greet() { return \"world\"; } }");
        assertClean("api_key = \"${API_KEY_PLACEHOLDER}\"");
        assertClean("password = \"replace-with-your-secret\"");
        assertClean("");
    }

    private void assertDetected(String expectedCategory, String content) {
        SecretDetectionService.SecretScanResult result = service.scan(content);
        assertThat(result.detected()).isTrue();
        assertThat(result.category()).isEqualTo(expectedCategory);
    }

    private void assertClean(String content) {
        SecretDetectionService.SecretScanResult result = service.scan(content);
        assertThat(result.detected()).isFalse();
        assertThat(result.category()).isNull();
    }
}
