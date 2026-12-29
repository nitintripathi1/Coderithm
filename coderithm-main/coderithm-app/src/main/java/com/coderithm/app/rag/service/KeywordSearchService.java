package com.coderithm.app.rag.service;

import com.coderithm.app.rag.domain.KeywordChunkMatch;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class KeywordSearchService {

    private static final int MAX_TERM_TOKENS = 8;
    private static final Pattern RAW_TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_./-]+");
    private static final Pattern ALPHANUM_TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_]+");
    private static final Pattern CAMEL_CASE_BOUNDARY = Pattern.compile("([a-z0-9])([A-Z])");

    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "by", "can", "could",
            "describe", "do", "does", "explain", "find", "for", "from", "how",
            "in", "into", "is", "it", "its", "me", "of", "on", "or", "show",
            "tell", "that", "the", "this", "to", "what", "when", "where",
            "which", "who", "why", "will", "with", "would"
    );

    private final JdbcTemplate jdbcTemplate;

    public KeywordSearchService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public List<KeywordChunkMatch> search(UUID repoId,
                                          String queryText,
                                          int topK,
                                          String language,
                                          String filePathPrefix) {
        if (repoId == null) {
            throw new IllegalArgumentException("repoId is required for keyword retrieval");
        }
        if (topK <= 0) {
            throw new IllegalArgumentException("topK must be positive");
        }
        if (queryText == null || queryText.isBlank()) {
            return List.of();
        }

        List<String> exactTerms = extractExactTerms(queryText);
        String tsQuery = buildTsQuery(queryText);
        if (exactTerms.isEmpty() && tsQuery == null) {
            return List.of();
        }

        List<Object> selectParams = new ArrayList<>();
        StringBuilder scoreExpr = new StringBuilder();
        if (tsQuery != null) {
            scoreExpr.append("COALESCE(ts_rank_cd(cc.search_vector, to_tsquery('simple', ?)), 0.0)");
            selectParams.add(tsQuery);
        } else {
            scoreExpr.append("0.0");
        }

        for (String term : exactTerms) {
            scoreExpr.append("""
                     + (CASE WHEN strpos(cc.file_path, ?) > 0 THEN 2.5
                             WHEN strpos(lower(cc.file_path), lower(?)) > 0 THEN 1.75
                             ELSE 0.0 END)
                     + (CASE WHEN strpos(cc.content, ?) > 0 THEN 1.5
                             WHEN strpos(lower(cc.content), lower(?)) > 0 THEN 0.5
                             ELSE 0.0 END)
                    """);
            selectParams.add(term);
            selectParams.add(term);
            selectParams.add(term);
            selectParams.add(term);
        }

        StringBuilder sql = new StringBuilder("SELECT cc.id, cc.repo_id, cc.file_path, cc.language, ")
                .append("cc.start_line, cc.end_line, cc.commit_sha, cc.content, ")
                .append("(").append(scoreExpr).append(") AS keyword_score ")
                .append("FROM code_chunks cc ")
                .append("WHERE cc.repo_id = ? ");

        List<Object> params = new ArrayList<>(selectParams);
        params.add(repoId);

        if (language != null && !language.isBlank()) {
            sql.append("AND cc.language = ? ");
            params.add(language.trim());
        }
        if (filePathPrefix != null && !filePathPrefix.isBlank()) {
            sql.append("AND cc.file_path LIKE ? ESCAPE '\\' ");
            params.add(escapeLikePrefix(filePathPrefix.trim()) + "%");
        }

        List<String> matchClauses = new ArrayList<>();
        if (tsQuery != null) {
            matchClauses.add("cc.search_vector @@ to_tsquery('simple', ?)");
            params.add(tsQuery);
        }
        for (String term : exactTerms) {
            matchClauses.add("strpos(lower(cc.file_path), lower(?)) > 0");
            params.add(term);
            matchClauses.add("strpos(lower(cc.content), lower(?)) > 0");
            params.add(term);
        }

        sql.append("AND (").append(String.join(" OR ", matchClauses)).append(") ");
        sql.append("ORDER BY keyword_score DESC, cc.file_path ASC, cc.start_line ASC LIMIT ?");
        params.add(topK);

        return jdbcTemplate.query(sql.toString(), (rs, rowNum) -> new KeywordChunkMatch(
                rs.getObject("id", UUID.class),
                rs.getObject("repo_id", UUID.class),
                rs.getString("file_path"),
                rs.getString("language"),
                rs.getInt("start_line"),
                rs.getInt("end_line"),
                rs.getString("commit_sha"),
                rs.getString("content"),
                rs.getDouble("keyword_score")
        ), params.toArray());
    }

    List<String> extractExactTerms(String queryText) {
        Set<String> allTokens = new LinkedHashSet<>();
        Set<String> nonStopWords = new LinkedHashSet<>();
        Matcher matcher = RAW_TOKEN_PATTERN.matcher(queryText);
        while (matcher.find()) {
            String raw = trimEdgePunctuation(matcher.group());
            if (raw.length() < 2) {
                continue;
            }
            allTokens.add(raw);
            if (!STOP_WORDS.contains(raw.toLowerCase(Locale.ROOT))) {
                nonStopWords.add(raw);
            }
        }
        Set<String> selected = nonStopWords.isEmpty() ? allTokens : nonStopWords;
        return selected.stream()
                .limit(MAX_TERM_TOKENS)
                .toList();
    }

    String buildTsQuery(String queryText) {
        String expanded = CAMEL_CASE_BOUNDARY.matcher(queryText).replaceAll("$1 $2");
        Set<String> allLexemes = new LinkedHashSet<>();
        Set<String> nonStopLexemes = new LinkedHashSet<>();

        collectLexemes(queryText, allLexemes, nonStopLexemes);
        collectLexemes(expanded, allLexemes, nonStopLexemes);

        Set<String> chosen = nonStopLexemes.isEmpty() ? allLexemes : nonStopLexemes;
        if (chosen.isEmpty()) {
            return null;
        }
        return chosen.stream()
                .limit(MAX_TERM_TOKENS * 2L)
                .reduce((a, b) -> a + " | " + b)
                .orElse(null);
    }

    private void collectLexemes(String text, Set<String> allLexemes, Set<String> nonStopLexemes) {
        Matcher matcher = ALPHANUM_TOKEN_PATTERN.matcher(text);
        while (matcher.find()) {
            String token = matcher.group().toLowerCase(Locale.ROOT);
            if (token.length() < 2) {
                continue;
            }
            allLexemes.add(token);
            if (!STOP_WORDS.contains(token)) {
                nonStopLexemes.add(token);
            }
        }
    }

    private String trimEdgePunctuation(String token) {
        int start = 0;
        int end = token.length();
        while (start < end && (token.charAt(start) == '.' || token.charAt(start) == '-' || token.charAt(start) == '/')) {
            start++;
        }
        while (end > start && (token.charAt(end - 1) == '.' || token.charAt(end - 1) == '-' || token.charAt(end - 1) == '/')) {
            end--;
        }
        return token.substring(start, end);
    }

    private String escapeLikePrefix(String prefix) {
        return prefix
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
