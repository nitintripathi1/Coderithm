package com.coderithm.app.rag.service;

import com.coderithm.app.rag.domain.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight deterministic second-stage reranker for hybrid retrieval candidates.
 * Combines base RRF score with identifier overlap, camelCase splitting, file-path match,
 * and vector/keyword dual-signal agreement.
 */
@Component
public class RetrievalReranker {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_]+");
    private static final Pattern CAMEL_SPLIT = Pattern.compile("([a-z0-9])([A-Z])");

    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "by", "can", "could",
            "does", "explain", "find", "for", "from", "how", "in", "into",
            "is", "it", "its", "of", "on", "or", "the", "this", "to", "what",
            "when", "where", "which", "who", "why", "with"
    );

    public List<RetrievedChunk> rerank(String query, List<RetrievedChunk> candidates, int topK) {
        if (candidates == null || candidates.isEmpty() || topK <= 0) {
            return List.of();
        }
        Set<String> exactQueryIdentifiers = extractIdentifiers(query);
        Set<String> normalizedQueryTerms = extractNormalizedTerms(query);

        return candidates.stream()
                .map(chunk -> new ScoredChunk(chunk, scoreCandidate(chunk, exactQueryIdentifiers, normalizedQueryTerms)))
                .sorted(Comparator.comparingDouble(ScoredChunk::rerankScore).reversed()
                        .thenComparing(sc -> sc.chunk().rrfScore(), Comparator.reverseOrder())
                        .thenComparing(sc -> sc.chunk().filePath())
                        .thenComparingInt(sc -> sc.chunk().startLine()))
                .limit(topK)
                .map(ScoredChunk::chunk)
                .toList();
    }

    private double scoreCandidate(RetrievedChunk chunk,
                                  Set<String> exactQueryIdentifiers,
                                  Set<String> normalizedQueryTerms) {
        double score = chunk.rrfScore() * 100.0;

        String filePath = chunk.filePath() != null ? chunk.filePath() : "";
        String lowerPath = filePath.toLowerCase(Locale.ROOT);
        String content = chunk.content() != null ? chunk.content() : "";
        String lowerContent = content.toLowerCase(Locale.ROOT);

        // Dual-signal agreement bonus when both semantic vector and lexical keyword found this chunk
        if (chunk.vectorRank() != null && chunk.keywordRank() != null) {
            score += 0.8;
        }

        // Exact symbol / identifier match bonus (strongly weighted in code search)
        int exactMatches = 0;
        for (String ident : exactQueryIdentifiers) {
            if (filePath.contains(ident)) {
                score += 1.4;
                exactMatches++;
            } else if (content.contains(ident)) {
                score += 0.9;
                exactMatches++;
            }
        }
        if (!exactQueryIdentifiers.isEmpty()) {
            score += ((double) exactMatches / exactQueryIdentifiers.size()) * 0.6;
        }

        // Normalized term coverage across path & content
        if (!normalizedQueryTerms.isEmpty()) {
            int pathHits = 0;
            int contentHits = 0;
            for (String term : normalizedQueryTerms) {
                if (lowerPath.contains(term)) {
                    pathHits++;
                }
                if (lowerContent.contains(term)) {
                    contentHits++;
                }
            }
            score += ((double) pathHits / normalizedQueryTerms.size()) * 1.1;
            score += ((double) contentHits / normalizedQueryTerms.size()) * 1.0;
        }

        return score;
    }

    private Set<String> extractIdentifiers(String query) {
        Set<String> idents = new LinkedHashSet<>();
        if (query == null || query.isBlank()) {
            return idents;
        }
        Matcher m = TOKEN_PATTERN.matcher(query);
        while (m.find()) {
            String tok = m.group();
            boolean hasCamelOrSnake = tok.contains("_") || !tok.equals(tok.toLowerCase(Locale.ROOT));
            if (tok.length() >= 3 && (hasCamelOrSnake || !STOP_WORDS.contains(tok.toLowerCase(Locale.ROOT)))) {
                idents.add(tok);
            }
        }
        return idents;
    }

    private Set<String> extractNormalizedTerms(String query) {
        Set<String> terms = new LinkedHashSet<>();
        if (query == null || query.isBlank()) {
            return terms;
        }
        String splitCamel = CAMEL_SPLIT.matcher(query).replaceAll("$1 $2");
        Matcher m = TOKEN_PATTERN.matcher(splitCamel);
        while (m.find()) {
            String lower = m.group().toLowerCase(Locale.ROOT);
            if (lower.length() >= 2 && !STOP_WORDS.contains(lower)) {
                terms.add(lower);
            }
        }
        return terms;
    }

    private record ScoredChunk(RetrievedChunk chunk, double rerankScore) {
    }
}
