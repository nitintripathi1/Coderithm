package com.coderithm.app.common.security;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Masks credentials, API keys, PII, dangerous markup, and control characters before
 * data leaves the application in API responses, SSE streams, tool outputs, error responses, or audit logs.
 */
@Component
public class SensitiveDataSanitizer {

    private static final String REDACTED_SECRET = "[REDACTED_SECRET]";
    private static final String REDACTED_JWT = "[REDACTED_JWT]";
    private static final String REDACTED_PRIVATE_KEY = "[REDACTED_PRIVATE_KEY]";
    private static final String REDACTED_EMAIL = "[REDACTED_EMAIL]";
    private static final String REDACTED_PHONE = "[REDACTED_PHONE]";
    private static final String REDACTED_SSN = "[REDACTED_SSN]";
    private static final String REDACTED_CARD = "[REDACTED_CARD]";

    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");

    // HTML / script sanitization
    private static final Pattern SCRIPT_TAG = Pattern.compile(
            "(?is)<\\s*(script|iframe|object|embed)\\b[^>]*>(.*?<\\s*/\\s*\\1\\s*>)?");
    private static final Pattern JAVASCRIPT_URI = Pattern.compile("(?i)\\b(?:javascript|vbscript|data:text/html)\\s*:");
    private static final Pattern EVENT_HANDLER_ATTR = Pattern.compile("(?i)\\bon[a-z]{2,24}\\s*=");

    // Secret patterns
    private static final Pattern PRIVATE_KEY_BLOCK = Pattern.compile(
            "-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY-----[\\s\\S]*?(?:-----END (?:[A-Z0-9 ]+ )?PRIVATE KEY-----|$)");
    private static final Pattern BEARER_TOKEN = Pattern.compile(
            "(?i)(Authorization\\s*[:=]\\s*Bearer\\s+|Bearer\\s+)([A-Za-z0-9._\\-+/=]{16,})");
    private static final Pattern GOOGLE_API_HEADER = Pattern.compile(
            "(?i)(x-goog-api-key\\s*[:=]\\s*)([A-Za-z0-9_\\-]{12,})");
    private static final Pattern DATABASE_CREDENTIAL_URI = Pattern.compile(
            "(?i)((?:jdbc:)?(?:postgresql|postgres|mysql|mariadb|mongodb|redis)://[^:/\\s@]+:)([^@\\s/]+)(@[^\\s\"']+)");
    private static final Pattern SPECIFIC_TOKENS = Pattern.compile(
            "\\b("
                    + "gh[pousr]_[A-Za-z0-9]{20,}"
                    + "|github_pat_[A-Za-z0-9_]{20,}"
                    + "|gsk_[A-Za-z0-9]{16,}"
                    + "|AIza[0-9A-Za-z\\-_]{20,}"
                    + "|AKIA[0-9A-Z]{16}"
                    + "|ASIA[0-9A-Z]{16}"
                    + "|sk-ant-[A-Za-z0-9\\-_]{16,}"
                    + "|sk-[A-Za-z0-9\\-_]{20,}"
                    + "|sk_(?:live|test)_[A-Za-z0-9]{16,}"
                    + "|pk_(?:live|test)_[A-Za-z0-9]{16,}"
                    + "|xox[baprs]-[A-Za-z0-9-]{10,}"
                    + "|SG\\.[A-Za-z0-9_\\-]{16,}\\.[A-Za-z0-9_\\-]{16,}"
                    + "|hf_[A-Za-z0-9]{20,}"
                    + ")\\b");
    private static final Pattern JWT_TOKEN = Pattern.compile(
            "\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b");
    private static final Pattern SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)((?:api[_-]?key|secret|password|passwd|access[_-]?token|refresh[_-]?token|client[_-]?secret|private[_-]?key)"
                    + "\\s*[:=]\\s*[\"']?)([^\"'\\s,;}{\\]\\r\\n]{8,})([\"']?)");

    // PII patterns
    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern SSN_PATTERN = Pattern.compile(
            "\\b(?!000|666|9\\d{2})\\d{3}-(?!00)\\d{2}-(?!0000)\\d{4}\\b");
    private static final Pattern PHONE_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9-])(?:\\+?1[-.\\s]?)?(?:\\(\\d{3}\\)|\\d{3})[-.\\s]\\d{3}[-.\\s]\\d{4}\\b");
    private static final Pattern CARD_CANDIDATE_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9-])(?:\\d[ -]?){13,19}(?![A-Za-z0-9-])");

    private static final Pattern INTERNAL_SQL_LEAK = Pattern.compile(
            "(?is)\\b(?:PSQLException|SQLState|JDBC|org\\.postgresql|Relation \"[^\"]+\")\\b.*");

    public String sanitizeOutputText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String clean = sanitizeControlCharacters(text);
        clean = maskSecretsAndPii(clean);
        clean = SCRIPT_TAG.matcher(clean).replaceAll("[REMOVED_UNSAFE_HTML]");
        clean = JAVASCRIPT_URI.matcher(clean).replaceAll("unsafe-uri:");
        clean = EVENT_HANDLER_ATTR.matcher(clean).replaceAll("data-removed-handler=");
        return clean;
    }

    public String sanitizeStreamDelta(String delta) {
        if (delta == null || delta.isEmpty()) {
            return delta;
        }
        String clean = sanitizeControlCharacters(delta);
        clean = maskSecretsAndPii(clean);
        clean = SCRIPT_TAG.matcher(clean).replaceAll("[REMOVED_UNSAFE_HTML]");
        clean = JAVASCRIPT_URI.matcher(clean).replaceAll("unsafe-uri:");
        return clean;
    }

    public String sanitizeErrorMessage(String message) {
        if (message == null || message.isBlank()) {
            return "Request could not be processed";
        }
        String clean = sanitizeControlCharacters(message).trim();
        clean = maskSecretsAndPii(clean);
        if (INTERNAL_SQL_LEAK.matcher(clean).find()) {
            return "Internal data processing error";
        }
        return clean.length() > 500 ? clean.substring(0, 500) + "..." : clean;
    }

    public String sanitizeControlCharacters(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return CONTROL_CHARS.matcher(text).replaceAll("");
    }

    public String maskSecretsAndPii(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = PRIVATE_KEY_BLOCK.matcher(text).replaceAll(REDACTED_PRIVATE_KEY);
        masked = BEARER_TOKEN.matcher(masked).replaceAll("$1" + REDACTED_SECRET);
        masked = GOOGLE_API_HEADER.matcher(masked).replaceAll("$1" + REDACTED_SECRET);
        masked = DATABASE_CREDENTIAL_URI.matcher(masked).replaceAll("$1" + REDACTED_SECRET + "$3");
        masked = SPECIFIC_TOKENS.matcher(masked).replaceAll(REDACTED_SECRET);
        masked = JWT_TOKEN.matcher(masked).replaceAll(REDACTED_JWT);
        masked = SECRET_ASSIGNMENT.matcher(masked).replaceAll(mr -> {
            String value = mr.group(2);
            if (isPlaceholder(value)) {
                return mr.group(0);
            }
            return Matcher.quoteReplacement(mr.group(1) + REDACTED_SECRET + mr.group(3));
        });
        masked = SSN_PATTERN.matcher(masked).replaceAll(REDACTED_SSN);
        masked = maskCreditCards(masked);
        masked = EMAIL_PATTERN.matcher(masked).replaceAll(REDACTED_EMAIL);
        masked = PHONE_PATTERN.matcher(masked).replaceAll(REDACTED_PHONE);
        return masked;
    }

    public Map<String, Object> sanitizeArgumentMap(Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> sanitized = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : input.entrySet()) {
            sanitized.put(entry.getKey(), sanitizeObject(entry.getValue()));
        }
        return sanitized;
    }

    private Object sanitizeObject(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String str) {
            return sanitizeOutputText(str);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(String.valueOf(entry.getKey()), sanitizeObject(entry.getValue()));
            }
            return copy;
        }
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) {
                copy.add(sanitizeObject(item));
            }
            return copy;
        }
        return value;
    }

    private String maskCreditCards(String input) {
        Matcher matcher = CARD_CANDIDATE_PATTERN.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String candidate = matcher.group();
            String digitsOnly = candidate.replaceAll("[^0-9]", "");
            if (digitsOnly.length() >= 13 && digitsOnly.length() <= 19 && passesLuhn(digitsOnly)) {
                matcher.appendReplacement(sb, REDACTED_CARD);
            } else {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(candidate));
            }
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private boolean passesLuhn(String digits) {
        int sum = 0;
        boolean alternate = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (alternate) {
                n *= 2;
                if (n > 9) {
                    n = (n % 10) + 1;
                }
            }
            sum += n;
            alternate = !alternate;
        }
        return sum % 10 == 0;
    }

    private boolean isPlaceholder(String value) {
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("${")
                || lower.contains("placeholder")
                || lower.contains("replace-with")
                || lower.contains("changeme")
                || lower.contains("example")
                || lower.contains("redacted");
    }
}
