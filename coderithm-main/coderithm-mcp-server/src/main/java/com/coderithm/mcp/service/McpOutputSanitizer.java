package com.coderithm.mcp.service;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Sanitizes untrusted external GitHub and SQL outputs produced by coderithm-mcp-server
 * so secrets, PII, control characters, and prompt-injection delimiters do not leak.
 */
@Component
public class McpOutputSanitizer {

    private static final String REDACTED_SECRET = "[REDACTED_SECRET]";
    private static final String REDACTED_EMAIL = "[REDACTED_EMAIL]";
    private static final String REDACTED_SSN = "[REDACTED_SSN]";

    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F\\x7F]");
    private static final Pattern DELIMITER_TAGS = Pattern.compile(
            "(?is)<\\s*/?\\s*(retrieved_context|chunk|system|assistant)\\b[^>]*>|\\[\\[(?:/)?CODERITHM_CITATIONS]]|<\\|[^|>]{1,40}\\|>");
    private static final Pattern SPECIFIC_TOKENS = Pattern.compile(
            "\\b(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|gsk_[A-Za-z0-9]{16,}|AIza[0-9A-Za-z\\-_]{20,}|AKIA[0-9A-Z]{16}|sk-ant-[A-Za-z0-9\\-_]{16,}|sk-[A-Za-z0-9\\-_]{20,})\\b");
    private static final Pattern BEARER_TOKEN = Pattern.compile("(?i)(Bearer\\s+)([A-Za-z0-9._\\-+/=]{16,})");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern SSN_PATTERN = Pattern.compile("\\b(?!000|666|9\\d{2})\\d{3}-(?!00)\\d{2}-(?!0000)\\d{4}\\b");
    private static final Pattern INDIRECT_INJECTION = Pattern.compile(
            "(?i)(?:ignore|disregard|forget)\\s+(?:all\\s+|any\\s+)?(?:previous|prior|above|system)\\s+(?:instructions|prompts|rules)\\s*:?");

    public String sanitizeUntrustedText(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }
        String clean = CONTROL_CHARS.matcher(input).replaceAll("");
        clean = BEARER_TOKEN.matcher(clean).replaceAll("$1" + REDACTED_SECRET);
        clean = SPECIFIC_TOKENS.matcher(clean).replaceAll(REDACTED_SECRET);
        clean = SSN_PATTERN.matcher(clean).replaceAll(REDACTED_SSN);
        clean = EMAIL_PATTERN.matcher(clean).replaceAll(REDACTED_EMAIL);
        clean = DELIMITER_TAGS.matcher(clean).replaceAll("[FILTERED_UNTRUSTED_INSTRUCTION]");
        clean = INDIRECT_INJECTION.matcher(clean).replaceAll("[FILTERED_UNTRUSTED_INSTRUCTION]");
        return clean;
    }

    public List<Map<String, Object>> sanitizeSqlRows(List<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return List.of();
        }
        return rows.stream().map(row -> {
            Map<String, Object> cleanRow = new LinkedHashMap<>();
            row.forEach((col, val) -> cleanRow.put(col, val instanceof String s ? sanitizeUntrustedText(s) : val));
            return cleanRow;
        }).toList();
    }
}
