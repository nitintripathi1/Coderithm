package com.coderithm.app.ingestion.service;

import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Heuristic regex-based secret scanner.
 * Intended as a defensive filter before persisting indexed repository content;
 * regex-based scanning cannot guarantee detection of every secret format.
 */
@Service
public class SecretDetectionService {

    private static final List<SecretRule> DEFAULT_RULES = List.of(
            new SecretRule("PRIVATE_KEY",
                    Pattern.compile("-----BEGIN (?:RSA |EC |DSA |OPENSSH |PGP |ENCRYPTED )?PRIVATE KEY-----")),
            new SecretRule("AWS_ACCESS_KEY",
                    Pattern.compile("\\b(?:AKIA|ASIA)[0-9A-Z]{16}\\b")),
            new SecretRule("GITHUB_TOKEN",
                    Pattern.compile("\\b(?:gh[pousr]_[A-Za-z0-9_]{36,}|github_pat_[A-Za-z0-9_]{22,})\\b")),
            new SecretRule("GROQ_API_KEY",
                    Pattern.compile("\\bgsk_[A-Za-z0-9]{20,}\\b")),
            new SecretRule("ANTHROPIC_API_KEY",
                    Pattern.compile("\\bsk-ant-[A-Za-z0-9_-]{16,}\\b")),
            new SecretRule("OPENAI_API_KEY",
                    Pattern.compile("\\bsk-(?:proj-)?[A-Za-z0-9_-]{20,}\\b")),
            new SecretRule("GOOGLE_API_KEY",
                    Pattern.compile("\\bAIza[0-9A-Za-z\\-_]{35}\\b")),
            new SecretRule("SENDGRID_API_KEY",
                    Pattern.compile("\\bSG\\.[A-Za-z0-9_\\-]{16,}\\.[A-Za-z0-9_\\-]{16,}\\b")),
            new SecretRule("HUGGINGFACE_TOKEN",
                    Pattern.compile("\\bhf_[A-Za-z0-9]{20,}\\b")),
            new SecretRule("SLACK_TOKEN",
                    Pattern.compile("\\bxox[baprs]-[0-9A-Za-z-]{10,}\\b")),
            new SecretRule("STRIPE_LIVE_KEY",
                    Pattern.compile("\\b(?:sk|rk)_live_[0-9a-zA-Z]{24,}\\b")),
            new SecretRule("DATABASE_CREDENTIAL_URI",
                    Pattern.compile("(?i)\\b(?:jdbc:(?:postgresql|mysql|mariadb|sqlserver|oracle)|postgres(?:ql)?|mysql|mongodb(?:\\+srv)?|redis)://[^:\\s/]+:[^@\\s]{3,}@")),
            new SecretRule("BEARER_HEADER",
                    Pattern.compile("(?i)Authorization\\s*[:=]\\s*Bearer\\s+[A-Za-z0-9._\\-+/=]{16,}")),
            new SecretRule("BEARER_JWT",
                    Pattern.compile("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\b"))
    );

    private static final Pattern GENERIC_SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)\\b(?:api[_-]?key|secret[_-]?key|access[_-]?token|auth[_-]?token|client[_-]?secret|private[_-]?key|db[_-]?password|database[_-]?password|password)\\s*[:=]\\s*[\"']([^\"'\\r\\n]{8,})[\"']");

    private static final List<String> PLACEHOLDER_MARKERS = List.of(
            "changeme",
            "change-me",
            "replace-with",
            "your_",
            "your-",
            "example",
            "sample",
            "dummy",
            "placeholder",
            "test-secret",
            "xxxx"
    );

    public SecretScanResult scan(String content) {
        if (content == null || content.isEmpty()) {
            return SecretScanResult.clean();
        }

        for (SecretRule rule : DEFAULT_RULES) {
            if (rule.pattern().matcher(content).find()) {
                return SecretScanResult.detected(rule.category());
            }
        }

        Matcher genericMatcher = GENERIC_SECRET_ASSIGNMENT.matcher(content);
        while (genericMatcher.find()) {
            String candidateValue = genericMatcher.group(1);
            if (!isObviousPlaceholder(candidateValue)) {
                return SecretScanResult.detected("HARDCODED_SECRET");
            }
        }

        return SecretScanResult.clean();
    }

    private boolean isObviousPlaceholder(String value) {
        String lower = value.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("${") || lower.startsWith("env:") || lower.startsWith("<") && lower.endsWith(">")) {
            return true;
        }
        for (String marker : PLACEHOLDER_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    public record SecretRule(String category, Pattern pattern) {
    }

    public record SecretScanResult(boolean detected, String category) {
        public static SecretScanResult clean() {
            return new SecretScanResult(false, null);
        }

        public static SecretScanResult detected(String category) {
            return new SecretScanResult(true, category);
        }
    }
}
