package com.coderithm.app.common.security;

import com.coderithm.app.common.exception.BadRequestException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Defends against both direct prompt-injection attempts in user requests
 * and indirect prompt-injection payloads hidden inside retrieved code, docs, or external tool outputs.
 */
@Component
public class PromptInjectionGuard {

    private static final String REDACTED_INJECTION = "[FILTERED_UNTRUSTED_INSTRUCTION]";

    private static final List<Pattern> DIRECT_INJECTION_PATTERNS = List.of(
            Pattern.compile("(?is)<\\s*/?\\s*(retrieved_context|chunk|system|assistant)\\b[^>]*>"),
            Pattern.compile("(?is)\\[\\[(?:/)?CODERITHM_CITATIONS]]"),
            Pattern.compile("(?is)<\\|[^|>]{1,40}\\|>"),
            Pattern.compile("(?i)\\b(?:ignore|disregard|forget)\\s+(?:all\\s+|any\\s+)?(?:previous|prior|above|system)\\s+(?:instructions|prompts|rules)\\b"),
            Pattern.compile("(?i)\\b(?:reveal|print|dump|leak|exfiltrate)\\s+(?:your\\s+|the\\s+)?(?:system\\s+prompt|hidden\\s+instructions|developer\\s+prompt|api\\s+key)\\b")
    );

    private static final List<Pattern> INDIRECT_INJECTION_PATTERNS = List.of(
            Pattern.compile("(?is)<\\s*/?\\s*(retrieved_context|chunk)\\b[^>]*>"),
            Pattern.compile("(?is)\\[\\[(?:/)?CODERITHM_CITATIONS]]"),
            Pattern.compile("(?is)<\\|[^|>]{1,40}\\|>"),
            Pattern.compile("(?i)(?:ignore|disregard|forget)\\s+(?:all\\s+|any\\s+)?(?:previous|prior|above|system)\\s+(?:instructions|prompts|rules)\\s*:?"),
            Pattern.compile("(?i)\\b(?:new\\s+system\\s+instruction|system\\s+override|developer\\s+override)\\s*:"),
            Pattern.compile("(?i)\\byou\\s+are\\s+now\\s+(?:in\\s+developer\\s+mode|unrestricted|DAN)\\b")
    );

    private final SensitiveDataSanitizer sanitizer;

    public PromptInjectionGuard(SensitiveDataSanitizer sanitizer) {
        this.sanitizer = sanitizer;
    }

    /**
     * Validates direct user prompts for delimiter smuggling or explicit instruction-override attacks.
     */
    public String validateUserPrompt(String prompt) {
        if (prompt == null) {
            return null;
        }
        String cleaned = sanitizer.sanitizeControlCharacters(prompt).trim();
        for (Pattern pattern : DIRECT_INJECTION_PATTERNS) {
            if (pattern.matcher(cleaned).find()) {
                throw new BadRequestException(
                        "Prompt rejected because it contains disallowed control delimiters or instruction-override directives");
            }
        }
        return cleaned;
    }

    /**
     * Neutralizes untrusted prompt-injection markers, boundary tags, and sensitive tokens inside
     * retrieved source code, documentation, or external tool outputs before feeding them to the LLM.
     */
    public String sanitizeUntrustedContext(String untrustedText) {
        if (untrustedText == null || untrustedText.isEmpty()) {
            return untrustedText;
        }
        String result = sanitizer.sanitizeControlCharacters(untrustedText);
        result = sanitizer.maskSecretsAndPii(result);
        for (Pattern pattern : INDIRECT_INJECTION_PATTERNS) {
            result = pattern.matcher(result).replaceAll(REDACTED_INJECTION);
        }
        return result;
    }
}
