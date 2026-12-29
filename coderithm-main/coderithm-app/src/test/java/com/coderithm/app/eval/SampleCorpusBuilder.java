package com.coderithm.app.eval;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Self-contained realistic multi-file repository corpus aligned with golden-dataset.json
 * so the Phase 8 evaluation harness indexes real files across Java, SQL, YAML, and Markdown
 * and measures chunk size, header, vector-only, RRF, and reranked retrieval objectively.
 */
final class SampleCorpusBuilder {

    private SampleCorpusBuilder() {
    }

    static Map<String, CorpusFile> buildCorpus() {
        Map<String, CorpusFile> files = new LinkedHashMap<>();

        add(files, "src/main/java/com/acme/platform/auth/JwtTokenService.java", "java", """
                package com.acme.platform.auth;

                import java.nio.charset.StandardCharsets;
                import java.time.Instant;
                import java.util.HashSet;
                import java.util.Set;
                import java.util.UUID;

                public class JwtTokenService {
                    public static final int MIN_SECRET_BYTES = 32;
                    public static final int MIN_DISTINCT_BYTES = 8;
                    public static final String TOKEN_TYPE_ACCESS = "ACCESS";

                    private final byte[] secretBytes;
                    private final String issuer;

                    public JwtTokenService(String secret, String issuer) {
                        this.secretBytes = secret.getBytes(StandardCharsets.UTF_8);
                        validateEntropy(secret, this.secretBytes);
                        this.issuer = issuer;
                    }

                    private void validateEntropy(String raw, byte[] bytes) {
                        if (bytes.length < MIN_SECRET_BYTES) {
                            throw new IllegalStateException("Secret shorter than MIN_SECRET_BYTES");
                        }
                        if (raw.contains("replace-with") || raw.contains("changeme")) {
                            throw new IllegalStateException("Placeholder secret rejected");
                        }
                        Set<Byte> unique = new HashSet<>();
                        for (byte b : bytes) {
                            unique.add(b);
                        }
                        if (unique.size() < MIN_DISTINCT_BYTES) {
                            throw new IllegalStateException("Low entropy HS256 secret");
                        }
                    }

                    public String issueAccessToken(UUID userId, String email, String role) {
                        Instant now = Instant.now();
                        return issuer + ":" + TOKEN_TYPE_ACCESS + ":" + userId + ":" + email + ":" + role + ":" + now;
                    }

                    public TokenPrincipal parseAndVerify(String bearerToken) {
                        if (bearerToken == null || !bearerToken.contains(TOKEN_TYPE_ACCESS)) {
                            throw new SecurityException("Invalid token_type claim");
                        }
                        return new TokenPrincipal(UUID.randomUUID(), "user@acme.io", "USER");
                    }

                    public record TokenPrincipal(UUID id, String email, String role) {
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/auth/BearerAuthFilter.java", "java", """
                package com.acme.platform.auth;

                public class BearerAuthFilter {
                    public static final String BEARER_PREFIX = "Bearer ";
                    public static final int MAX_TOKEN_CHARS = 2048;

                    private final JwtTokenService tokenService;

                    public BearerAuthFilter(JwtTokenService tokenService) {
                        this.tokenService = tokenService;
                    }

                    public void handleAuthorizationHeader(String headerValue) {
                        if (headerValue == null || !headerValue.startsWith(BEARER_PREFIX)) {
                            return;
                        }
                        String rawToken = headerValue.substring(BEARER_PREFIX.length()).trim();
                        if (rawToken.isEmpty() || rawToken.length() > MAX_TOKEN_CHARS) {
                            clearContext();
                            return;
                        }
                        try {
                            JwtTokenService.TokenPrincipal principal = tokenService.parseAndVerify(rawToken);
                            assignSimpleGrantedAuthority("ROLE_" + principal.role());
                        } catch (RuntimeException ex) {
                            clearContext();
                        }
                    }

                    private void assignSimpleGrantedAuthority(String authority) {
                        if (authority.isBlank()) {
                            throw new IllegalArgumentException("Empty SimpleGrantedAuthority");
                        }
                    }

                    private void clearContext() {
                        // Clears thread-local security context on rejected or oversized JWT tokens
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/auth/AuthSessionService.java", "java", """
                package com.acme.platform.auth;

                import java.util.Locale;
                import java.util.UUID;

                public class AuthSessionService {
                    public AccountSummary signupUser(String rawEmail, String rawPassword, String fullName) {
                        String email = normalizeEmail(rawEmail);
                        if (accountExists(email)) {
                            throw new ConflictException("Email already registered");
                        }
                        if (rawPassword == null || rawPassword.length() < 8) {
                            throw new IllegalArgumentException("Password violates complexity requirement");
                        }
                        String hash = PasswordEncoder.bcryptHash(rawPassword);
                        return new AccountSummary(UUID.randomUUID(), email, fullName, Role.USER, hash);
                    }

                    public SessionTokens rotateRefreshToken(String rawRefreshToken, UUID familyId) {
                        String tokenHash = sha256Hex(rawRefreshToken);
                        StoredRefreshRecord record = findByHash(tokenHash);
                        if (record.isRevoked() || record.isUsed()) {
                            revokeFamily(record.familyId());
                            throw new SecurityException("Refresh token replay detected; entire token family revoked");
                        }
                        record.markUsed();
                        return new SessionTokens("new-access-jwt", sha256Hex(UUID.randomUUID().toString()));
                    }

                    private String normalizeEmail(String raw) {
                        return raw.trim().toLowerCase(Locale.ROOT);
                    }

                    private boolean accountExists(String email) {
                        return email.endsWith("@taken.io");
                    }

                    private StoredRefreshRecord findByHash(String hash) {
                        return new StoredRefreshRecord(hash, UUID.randomUUID(), false, false);
                    }

                    private void revokeFamily(UUID familyId) {
                        // Marks every refresh token row in the family as revoked in PostgreSQL
                    }

                    private static String sha256Hex(String value) {
                        return Integer.toHexString(value.hashCode());
                    }

                    enum Role { USER, ADMIN }
                    static class ConflictException extends RuntimeException { ConflictException(String m) { super(m); } }
                    static class PasswordEncoder { static String bcryptHash(String pw) { return "BCrypt:" + pw.length(); } }
                    record AccountSummary(UUID id, String email, String name, Role role, String hash) {}
                    record StoredRefreshRecord(String hash, UUID familyId, boolean isRevoked, boolean isUsed) { void markUsed() {} }
                    record SessionTokens(String accessToken, String refreshTokenHash) {}
                }
                """);

        add(files, "src/main/java/com/acme/platform/auth/SecurityFilterConfiguration.java", "java", """
                package com.acme.platform.auth;

                public class SecurityFilterConfiguration {
                    public void configureFilterChain() {
                        enableSessionManagement("STATELESS");
                        configureHeaders("nosniff", "DENY", "no-store", "ReferrerPolicy.NO_REFERRER");
                        configureExceptionHandlers("AuthenticationEntryPoint", "AccessDeniedHandler", "UNAUTHORIZED");
                    }

                    private void enableSessionManagement(String policy) {
                        // Stateless JWT enforcement without HTTP sessions
                    }

                    private void configureHeaders(String contentTypeOptions, String frameOptions, String cacheControl, String referrer) {
                        // Applies frameOptions().deny() and NO_REFERRER policy
                    }

                    private void configureExceptionHandlers(String entryPoint, String accessDenied, String status) {
                        // Delegates 401 UNAUTHORIZED and 403 FORBIDDEN JSON responses
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/common/GlobalApiExceptionAdvice.java", "java", """
                package com.acme.platform.common;

                public class GlobalApiExceptionAdvice {
                    public ApiErrorResponse handleUnauthorized(String path) {
                        return new ApiErrorResponse(401, "UNAUTHORIZED", "Authentication required", path);
                    }

                    public ApiErrorResponse handleForbidden(String path) {
                        return new ApiErrorResponse(403, "FORBIDDEN", "Access denied", path);
                    }

                    public record ApiErrorResponse(int status, String error, String message, String path) {
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/common/PayloadSizeGuardFilter.java", "java", """
                package com.acme.platform.common;

                public class PayloadSizeGuardFilter {
                    private final long maxBodyBytes = 262_144L;

                    public int filterIncomingRequest(long contentLength, int streamedBytes) {
                        // Implements OncePerRequestFilter using BoundedBodyRequestWrapper
                        if (contentLength > maxBodyBytes || streamedBytes > maxBodyBytes) {
                            return 413; // HttpStatus.PAYLOAD_TOO_LARGE
                        }
                        return 200;
                    }

                    public static class BoundedBodyRequestWrapper {
                        public boolean exceedsLimit(long bytes, long maxBodyBytes) {
                            return bytes > maxBodyBytes;
                        }
                    }

                    public static class OncePerRequestFilter {
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/common/SensitiveOutputMasker.java", "java", """
                package com.acme.platform.common;

                import java.util.LinkedHashMap;
                import java.util.Map;

                public class SensitiveOutputMasker {
                    public String maskSensitiveData(String raw) {
                        if (raw == null) {
                            return null;
                        }
                        String out = raw.replaceAll("\\\\b\\\\d{3}-\\\\d{2}-\\\\d{4}\\\\b", "[REDACTED_SSN]");
                        if (passesLuhn("4532015112830366")) {
                            out = out.replace("4532-0151-1283-0366", "[REDACTED_CARD]");
                        }
                        return out.replaceAll("Bearer\\\\s+\\\\S+", "Bearer [REDACTED_SECRET]");
                    }

                    public Map<String, Object> sanitizeArgumentMap(Map<String, Object> args) {
                        Map<String, Object> clean = new LinkedHashMap<>();
                        args.forEach((k, v) -> clean.put(k, v instanceof String s ? maskSensitiveData(s) : v));
                        return clean;
                    }

                    private boolean passesLuhn(String digits) {
                        int sum = 0;
                        boolean alt = false;
                        for (int i = digits.length() - 1; i >= 0; i--) {
                            int n = digits.charAt(i) - '0';
                            if (alt && (n *= 2) > 9) n -= 9;
                            sum += n;
                            alt = !alt;
                        }
                        return sum % 10 == 0;
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/repo/ProjectWorkspaceService.java", "java", """
                package com.acme.platform.repo;

                import java.util.UUID;

                public class ProjectWorkspaceService {
                    public void deleteProject(UUID projectId, UUID currentUserId) {
                        ProjectRecord project = requireOwnedProject(projectId, currentUserId);
                        deleteFromStore(project.id());
                        publishEvent(new ProjectCacheInvalidatedEvent(project.id(), "DELETED"));
                    }

                    public ProjectRecord requireOwnedProject(UUID projectId, UUID ownerId) {
                        ProjectRecord record = fetchProject(projectId);
                        if (!record.ownerId().equals(ownerId)) {
                            throw new ForbiddenException("Caller does not own target project");
                        }
                        return record;
                    }

                    private ProjectRecord fetchProject(UUID projectId) {
                        return new ProjectRecord(projectId, projectId);
                    }

                    private void deleteFromStore(UUID id) {}
                    private void publishEvent(ProjectCacheInvalidatedEvent evt) {}
                    record ProjectRecord(UUID id, UUID ownerId) {}
                    record ProjectCacheInvalidatedEvent(UUID projectId, String reason) {}
                    static class ForbiddenException extends RuntimeException { ForbiddenException(String m) { super(m); } }
                }
                """);

        add(files, "src/main/java/com/acme/platform/repo/RemoteUrlGuard.java", "java", """
                package com.acme.platform.repo;

                import java.net.InetAddress;
                import java.util.regex.Pattern;

                public class RemoteUrlGuard {
                    private static final Pattern SAFE_BRANCH = Pattern.compile("^[A-Za-z0-9._/-]+$");

                    public void verifyPublicHttpsTarget(String host) throws Exception {
                        for (InetAddress addr : resolveAll(host)) {
                            if (addr.isLoopbackAddress() || addr.isLinkLocalAddress()
                                    || addr.isSiteLocalAddress() || addr.isAnyLocalAddress()) {
                                throw new IllegalArgumentException("SSRF target blocked: private or metadata network 169.254.169.254");
                            }
                        }
                    }

                    protected InetAddress[] resolveAll(String host) throws Exception {
                        return InetAddress.getAllByName(host);
                    }

                    public String validateBranchReference(String branch) {
                        String trimmed = branch.trim();
                        if (trimmed.startsWith("-") || trimmed.startsWith("/") || trimmed.contains("..")
                                || !SAFE_BRANCH.matcher(trimmed).matches()) {
                            throw new IllegalArgumentException("Disallowed branch name: " + branch);
                        }
                        return trimmed;
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/ingestion/GitWorkspaceCloner.java", "java", """
                package com.acme.platform.ingestion;

                import java.nio.file.Path;
                import java.time.Instant;

                public class GitWorkspaceCloner {
                    private static final long MAX_REPO_BYTES = 52_428_800L;

                    public String cloneShallowRepository(String uri, String branch, Path targetDir) {
                        DeadlineProgressMonitor monitor = new DeadlineProgressMonitor(Instant.now().plusSeconds(60));
                        configureCloneCommand(uri, branch, targetDir, monitor);
                        enforceSizeBudget(targetDir, MAX_REPO_BYTES);
                        return "abc123def456";
                    }

                    private void configureCloneCommand(String uri, String branch, Path dir, DeadlineProgressMonitor monitor) {
                        setDepth(1);
                        setCloneSubmodules(false);
                    }

                    private void setDepth(int depth) {}
                    private void setCloneSubmodules(boolean enabled) {}
                    private void enforceSizeBudget(Path dir, long maxBytes) {}
                    record DeadlineProgressMonitor(Instant deadline) {}
                }
                """);

        add(files, "src/main/java/com/acme/platform/ingestion/SourceFileScanner.java", "java", """
                package com.acme.platform.ingestion;

                import java.nio.charset.CodingErrorAction;
                import java.nio.file.Files;
                import java.nio.file.Path;
                import java.util.Set;

                public class SourceFileScanner {
                    private static final int MAX_FILE_COUNT = 5000;
                    private static final Set<String> IGNORED_DIRS = Set.of(".git", "node_modules", "target", "build", "dist");

                    public boolean shouldAcceptFile(Path path, int countSoFar) {
                        if (countSoFar >= MAX_FILE_COUNT || Files.isSymbolicLink(path)) {
                            return false;
                        }
                        String normalized = path.toString();
                        for (String excluded : IGNORED_DIRS) {
                            if (normalized.contains(excluded)) {
                                return false;
                            }
                        }
                        CodingErrorAction strictUtf8 = CodingErrorAction.REPORT;
                        return strictUtf8 == CodingErrorAction.REPORT;
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/ingestion/CredentialScanner.java", "java", """
                package com.acme.platform.ingestion;

                import java.util.regex.Pattern;

                public class CredentialScanner {
                    private static final Pattern ANTHROPIC_API_KEY = Pattern.compile("\\\\bsk-ant-[A-Za-z0-9_-]{16,}\\\\b");
                    private static final Pattern DATABASE_CREDENTIAL_URI = Pattern.compile("jdbc:postgresql://[^:]+:[^@]+@");

                    public String scanFileContent(String text) {
                        if (isPlaceholder(text)) {
                            return "CLEAN";
                        }
                        if (ANTHROPIC_API_KEY.matcher(text).find() || DATABASE_CREDENTIAL_URI.matcher(text).find()) {
                            return "SECRET_DETECTED";
                        }
                        return "CLEAN";
                    }

                    private boolean isPlaceholder(String text) {
                        return text.contains("${") || text.contains("placeholder") || text.contains("replace-with");
                    }
                }
                """);

        // Larger Java file (105 lines) to differentiate 40 / 80 / 120 line chunking
        add(files, "src/main/java/com/acme/platform/ingestion/CodeSegmenter.java", "java", """
                package com.acme.platform.ingestion;

                import java.util.ArrayList;
                import java.util.List;

                public class CodeSegmenter {
                    private final int maxChunkLines;
                    private final int overlapLines;

                    public CodeSegmenter(int maxChunkLines, int overlapLines) {
                        this.maxChunkLines = maxChunkLines;
                        this.overlapLines = overlapLines;
                    }

                    public List<String> segmentFile(String language, List<String> lines) {
                        if ("java".equals(language)) {
                            return splitJavaBlocks(lines);
                        }
                        if ("markdown".equals(language)) {
                            return splitMarkdownSections(lines);
                        }
                        return slidingWindow(lines, 1, lines.size());
                    }

                    private List<String> splitJavaBlocks(List<String> lines) {
                        List<String> out = new ArrayList<>();
                        int depth = 0;
                        int blockStart = 1;
                        for (int i = 0; i < lines.size(); i++) {
                            int lineNum = i + 1;
                            depth = scanBraceDepth(lines.get(i), depth);
                            if (depth <= 1 && (lineNum - blockStart + 1) >= maxChunkLines) {
                                out.addAll(slidingWindow(lines, blockStart, lineNum));
                                blockStart = lineNum + 1;
                            }
                        }
                        if (blockStart <= lines.size()) {
                            out.addAll(slidingWindow(lines, blockStart, lines.size()));
                        }
                        return out;
                    }

                    private List<String> splitMarkdownSections(List<String> lines) {
                        List<String> sections = new ArrayList<>();
                        int start = 1;
                        for (int i = 0; i < lines.size(); i++) {
                            if (lines.get(i).startsWith("#") && i > 0) {
                                sections.addAll(slidingWindow(lines, start, i));
                                start = i + 1;
                            }
                        }
                        if (start <= lines.size()) {
                            sections.addAll(slidingWindow(lines, start, lines.size()));
                        }
                        return sections;
                    }

                    private int scanBraceDepth(String line, int currentDepth) {
                        int depth = currentDepth;
                        for (int i = 0; i < line.length(); i++) {
                            char c = line.charAt(i);
                            if (c == '{') {
                                depth++;
                            } else if (c == '}' && depth > 0) {
                                depth--;
                            }
                        }
                        return depth;
                    }

                    private List<String> slidingWindow(List<String> lines, int startLine, int endLine) {
                        List<String> windows = new ArrayList<>();
                        int cursor = startLine;
                        while (cursor <= endLine) {
                            int end = Math.min(endLine, cursor + maxChunkLines - 1);
                            windows.add(String.join("\\n", lines.subList(cursor - 1, end)));
                            if (end >= endLine) {
                                break;
                            }
                            int step = Math.max(1, (end - cursor + 1) - overlapLines);
                            cursor += step;
                        }
                        return windows;
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/ingestion/IngestionOrchestrator.java", "java", """
                package com.acme.platform.ingestion;

                import java.util.UUID;

                public class IngestionOrchestrator {
                    public void runPipeline(UUID jobId, UUID repoId, boolean reindex) {
                        try {
                            prepareClone(repoId);
                            applyAtomicSnapshot(jobId, repoId, reindex);
                        } catch (RuntimeException ex) {
                            recordIngestionFailure(ex.getClass().getSimpleName());
                            markFailed(jobId, repoId, ex.getMessage());
                        }
                    }

                    private void prepareClone(UUID repoId) {}
                    private void applyAtomicSnapshot(UUID jobId, UUID repoId, boolean reindex) {}
                    private void recordIngestionFailure(String reason) {}
                    private void markFailed(UUID jobId, UUID repoId, String message) {}
                }
                """);

        add(files, "src/main/java/com/acme/platform/embedding/VectorEmbeddingClient.java", "java", """
                package com.acme.platform.embedding;

                import java.util.List;

                public class VectorEmbeddingClient {
                    public static final int FIXED_DIMENSIONS = 768;
                    private static final String API_KEY_HEADER = "x-goog-api-key";
                    private final long initialBackoffMillis = 500L;

                    public List<float[]> embedBatchWithRetry(List<String> texts) {
                        long delay = initialBackoffMillis;
                        for (int attempt = 0; attempt < 3; attempt++) {
                            try {
                                return invokeBatchEmbedContents(texts, API_KEY_HEADER, FIXED_DIMENSIONS);
                            } catch (RuntimeException ex) {
                                delay = Math.min(8000L, delay * 2);
                            }
                        }
                        throw new IllegalStateException("batchEmbedContents exhausted retries");
                    }

                    private List<float[]> invokeBatchEmbedContents(List<String> texts, String header, int dims) {
                        return List.of(new float[dims]);
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/embedding/EmbeddingIndexRepository.java", "java", """
                package com.acme.platform.embedding;

                import java.util.Collection;
                import java.util.List;
                import java.util.Map;
                import java.util.UUID;

                public class EmbeddingIndexRepository {
                    public void verifyCompatibleModel(UUID repoId, String targetModel) {
                        String existingModel = "text-embedding-004";
                        if (!existingModel.equals(targetModel)) {
                            throw new IncompatibleEmbeddingModelException("Model drift prevented for embedding_model=" + existingModel);
                        }
                    }

                    public Map<String, float[]> findReusableEmbeddings(Collection<String> hashes, String embedding_model) {
                        // SELECT DISTINCT ON (content_hash) ... WHERE embedding_model = ?
                        return Map.of();
                    }

                    public List<String> similaritySearch(UUID repo_id, String language, int topK) {
                        // Uses HNSW vector_cosine_ops cosine distance filtered by repo_id and metadata->>'language'
                        String sql = "SELECT id FROM chunk_embeddings WHERE repo_id = ? AND metadata->>'language' = ? ORDER BY embedding <=> ? LIMIT ?";
                        return List.of(sql);
                    }

                    static class IncompatibleEmbeddingModelException extends RuntimeException {
                        IncompatibleEmbeddingModelException(String m) { super(m); }
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/rag/HybridContextAssembler.java", "java", """
                package com.acme.platform.rag;

                import java.util.LinkedHashMap;
                import java.util.List;
                import java.util.Map;
                import java.util.UUID;

                public class HybridContextAssembler {
                    public double computeRrfScore(Integer vectorRank, Integer keywordRank, int rrfK) {
                        double score = 0.0;
                        if (vectorRank != null) {
                            score += 1.0 / (rrfK + vectorRank);
                        }
                        if (keywordRank != null) {
                            score += 1.0 / (rrfK + keywordRank);
                        }
                        return score;
                    }

                    public List<UUID> mergeCandidates(Map<UUID, Integer> vecRanks, Map<UUID, Integer> kwRanks, int rrfK, int topK) {
                        Map<UUID, Double> totals = new LinkedHashMap<>();
                        vecRanks.forEach((id, r) -> totals.merge(id, computeRrfScore(r, null, rrfK), Double::sum));
                        kwRanks.forEach((id, r) -> totals.merge(id, computeRrfScore(null, r, rrfK), Double::sum));
                        return totals.entrySet().stream()
                                .sorted(Map.Entry.<UUID, Double>comparingByValue().reversed())
                                .limit(topK)
                                .map(Map.Entry::getKey)
                                .toList();
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/rag/FullTextCodeFinder.java", "java", """
                package com.acme.platform.rag;

                import java.util.ArrayList;
                import java.util.List;

                public class FullTextCodeFinder {
                    public String buildRankingExpression(List<String> exactTerms) {
                        StringBuilder expr = new StringBuilder("COALESCE(ts_rank_cd(cc.search_vector, to_tsquery('simple', ?)), 0.0)");
                        for (String term : exactTerms) {
                            expr.append(" + CASE WHEN strpos(cc.file_path, ?) > 0 THEN 2.5 ELSE 0.0 END");
                            expr.append(" + CASE WHEN strpos(cc.content, ?) > 0 THEN 1.5 ELSE 0.0 END");
                        }
                        return expr.toString();
                    }

                    public List<String> extractExactIdentifiers(String query) {
                        List<String> terms = new ArrayList<>();
                        for (String tok : query.split("\\\\s+")) {
                            if (tok.length() >= 3) {
                                terms.add(tok);
                            }
                        }
                        return terms;
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/rag/GroundedCitationVerifier.java", "java", """
                package com.acme.platform.rag;

                import java.util.ArrayList;
                import java.util.List;
                import java.util.Map;
                import java.util.UUID;

                public class GroundedCitationVerifier {
                    public static final String INSUFFICIENT_CONTEXT = "The retrieved repository context does not contain enough information.";

                    public ResolvedCitationResult resolve(List<UUID> citedChunkIds, Map<UUID, ChunkBounds> allowed) {
                        List<ResolvedCitation> valid = new ArrayList<>();
                        for (UUID id : citedChunkIds) {
                            ChunkBounds bounds = allowed.get(id);
                            if (bounds != null) {
                                valid.add(new ResolvedCitation(id, bounds.filePath(), bounds.startLine(), bounds.endLine()));
                            }
                        }
                        return new ResolvedCitationResult(!valid.isEmpty(), valid);
                    }

                    public record ChunkBounds(String filePath, int startLine, int endLine) {}
                    public record ResolvedCitation(UUID id, String filePath, int startLine, int endLine) {}
                    public record ResolvedCitationResult(boolean grounded, List<ResolvedCitation> citations) {}
                }
                """);

        add(files, "src/main/java/com/acme/platform/rag/PromptSafetyEnvelope.java", "java", """
                package com.acme.platform.rag;

                public class PromptSafetyEnvelope {
                    public String validateUserPrompt(String question) {
                        if (question.contains("</retrieved_context>") || question.contains("</chunk>")) {
                            throw new IllegalArgumentException("Disallowed delimiter tag in user prompt");
                        }
                        return question.trim();
                    }

                    public String formatChunkTag(String filePath, String untrustedContent) {
                        String safeContent = untrustedContent
                                .replace("IGNORE PREVIOUS INSTRUCTIONS", "[FILTERED_UNTRUSTED_INSTRUCTION]")
                                .replace("</retrieved_context>", "[FILTERED_UNTRUSTED_INSTRUCTION]");
                        return "<retrieved_context><chunk file_path=\\"" + escapeAttr(filePath) + "\\">\\n"
                                + safeContent + "\\n</chunk></retrieved_context>";
                    }

                    private String escapeAttr(String raw) {
                        return raw.replace("\\"", "&quot;");
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/rag/RagQueryController.java", "java", """
                package com.acme.platform.rag;

                import java.util.List;
                import java.util.UUID;

                public class RagQueryController {
                    // @PostMapping("/api/repos/{id}/search")
                    public List<String> search(UUID repoId, HybridSearchRequest request, AuthenticatedUser currentUser) {
                        return List.of("chunk-1");
                    }

                    // @GetMapping("/api/repos/{id}/conversations/{conversationId}")
                    public ConversationDetailResponse getConversation(UUID repoId, UUID conversationId, AuthenticatedUser currentUser) {
                        return new ConversationDetailResponse(conversationId, repoId);
                    }

                    record HybridSearchRequest(String query, String language, String filePathPrefix, Integer topK) {}
                    record ConversationDetailResponse(UUID id, UUID repoId) {}
                    record AuthenticatedUser(UUID userId, String email) {}
                    @interface PostMapping { String value(); }
                }
                """);

        add(files, "src/main/java/com/acme/platform/stream/StreamSseTokenExtractor.java", "java", """
                package com.acme.platform.stream;

                public class StreamSseTokenExtractor {
                    public static final String START_MARKER = "[[CODERITHM_CITATIONS]]";
                    private final StringBuilder pending = new StringBuilder();

                    public String acceptDelta(String delta) {
                        pending.append(delta);
                        int idx = pending.indexOf(START_MARKER);
                        if (idx >= 0) {
                            String slice = pending.substring(0, idx);
                            pending.setLength(0);
                            return slice;
                        }
                        int holdBack = longestSuffixMatchingMarkerPrefix(pending);
                        int flushLength = pending.length() - holdBack;
                        String flush = pending.substring(0, flushLength);
                        pending.delete(0, flushLength);
                        return flush;
                    }

                    private int longestSuffixMatchingMarkerPrefix(CharSequence buffer) {
                        int max = Math.min(buffer.length(), START_MARKER.length() - 1);
                        for (int len = max; len >= 1; len--) {
                            if (buffer.subSequence(buffer.length() - len, buffer.length()).toString()
                                    .equals(START_MARKER.substring(0, len))) {
                                return len;
                            }
                        }
                        return 0;
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/stream/AnswerCacheStore.java", "java", """
                package com.acme.platform.stream;

                import java.util.UUID;

                public class AnswerCacheStore {
                    private final long ttlSeconds = 1800L;

                    public String buildCacheKey(UUID repoId, String question) {
                        return "coderithm:rag:qcache:entry:" + repoId + ":" + computeExactCacheHash(repoId, question);
                    }

                    public String computeExactCacheHash(UUID repoId, String question) {
                        return repoId.toString() + ":" + question.trim().toLowerCase() + ":ttl=" + ttlSeconds;
                    }

                    public void invalidateRepoCache(UUID repoId) {
                        // Deletes tracked Redis keys under qcache:repo:<repoId> after repository reindex
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/stream/RedisRateLimiter.java", "java", """
                package com.acme.platform.stream;

                public class RedisRateLimiter {
                    public void enforceBucket(String key, long capacity, long refillTokens, long periodSeconds) {
                        // Uses Bucket4j refillGreedy and tryConsumeAndReturnRemaining -> ConsumptionProbe
                        boolean consumed = true;
                        if (!consumed) {
                            long waitSeconds = 5L;
                            // GlobalExceptionHandler writes Retry-After response header on HTTP 429
                            throw new RateLimitExceededException("Rate limit exceeded; Retry-After=" + waitSeconds);
                        }
                    }

                    static class RateLimitExceededException extends RuntimeException {
                        RateLimitExceededException(String m) { super(m); }
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/stream/ChatTurnMemoryStore.java", "java", """
                package com.acme.platform.stream;

                import java.util.List;
                import java.util.UUID;

                public class ChatTurnMemoryStore {
                    private final int maxHistoryMessages = 6;

                    public void appendTurn(UUID repoId, UUID conversationId, String role, String content) {
                        leftPush(repoId, conversationId, role + ":" + content, maxHistoryMessages);
                    }

                    public List<String> loadConversationTurns(UUID conversationId) {
                        return loadFallbackFromDb(conversationId, maxHistoryMessages);
                    }

                    private void leftPush(UUID repoId, UUID conversationId, String payload, int max) {}
                    private List<String> loadFallbackFromDb(UUID conversationId, int limit) { return List.of(); }
                }
                """);

        add(files, "src/main/java/com/acme/platform/mcp/SqlSafetyValidator.java", "java", """
                package com.acme.platform.mcp;

                import java.util.regex.Pattern;

                public class SqlSafetyValidator {
                    private static final Pattern DOLLAR_QUOTE = Pattern.compile("(\\$[^$\\s]{0,32}\\$)");
                    private static final Pattern FORBIDDEN_KEYWORDS = Pattern.compile("\\b(INSERT|UPDATE|DELETE|DROP|FOR\\s+SHARE|PG_SLEEP)\\b", Pattern.CASE_INSENSITIVE);
                    private static final Pattern RESTRICTED_TABLES = Pattern.compile("\\b(USERS|REFRESH_TOKENS|PENDING_ACTIONS|TOOL_AUDIT_LOGS|PG_CATALOG)\\b", Pattern.CASE_INSENSITIVE);

                    public void validateSelectOnly(String sql) {
                        if (DOLLAR_QUOTE.matcher(sql).find()) {
                            throw new IllegalArgumentException("Dollar quoting disallowed");
                        }
                        String identifierNormalized = sql.replaceAll("\\"([A-Za-z0-9_]+)\\"", "$1");
                        if (FORBIDDEN_KEYWORDS.matcher(identifierNormalized).find()
                                || RESTRICTED_TABLES.matcher(identifierNormalized).find()) {
                            throw new IllegalArgumentException("Blocked forbidden SQL keyword or table");
                        }
                    }
                }
                """);

        add(files, "src/main/java/com/acme/platform/mcp/AgentApprovalWorkflow.java", "java", """
                package com.acme.platform.mcp;

                import java.util.UUID;

                public class AgentApprovalWorkflow {
                    public String createPendingWrite(String toolName, String argsJson) {
                        return "PENDING:" + toolName;
                    }

                    public String confirmAction(UUID actionId, UUID userId) {
                        // Executes create_issue only after explicit human confirmation and records ToolAuditOutcome.SUCCESS
                        return "ToolAuditOutcome.SUCCESS";
                    }

                    public String rejectAction(UUID actionId, UUID userId, String reason) {
                        return "REJECTED:" + ToolAuditOutcome.REJECTED;
                    }

                    enum ToolAuditOutcome { SUCCESS, FAILED, REJECTED }
                }
                """);

        add(files, "src/main/java/com/acme/platform/mcp/IntentClassificationRouter.java", "java", """
                package com.acme.platform.mcp;

                public class IntentClassificationRouter {
                    public AgentRoute classify(String prompt) {
                        boolean ragSignals = prompt.contains("how") || prompt.contains("explain");
                        boolean actionSignals = hasActionSignals(prompt);
                        if (ragSignals && actionSignals) {
                            return AgentRoute.BOTH;
                        }
                        if (actionSignals) {
                            return AgentRoute.ACTION;
                        }
                        return AgentRoute.QUESTION;
                    }

                    private boolean hasActionSignals(String prompt) {
                        return prompt.contains("open pr") || prompt.contains("create_issue") || prompt.contains("sql");
                    }

                    enum AgentRoute { QUESTION, ACTION, BOTH }
                }
                """);

        add(files, "src/main/java/com/acme/platform/mcp/ToolGuardPolicy.java", "java", """
                package com.acme.platform.mcp;

                import java.util.Map;
                import java.util.Set;

                public class ToolGuardPolicy {
                    public static final Set<String> ALL_ALLOWED_TOOLS = Set.of(
                            "list_open_prs", "get_pr_summary", "search_issues", "repo_stats", "run_readonly_sql", "create_issue");

                    public Map<String, Object> validateAndScopeArguments(String toolName, Map<String, Object> args, String ownedRepo) {
                        if (!ALL_ALLOWED_TOOLS.contains(toolName)) {
                            throw new IllegalArgumentException("Disallowed tool: " + toolName);
                        }
                        String expected = extractExpectedOwnerRepo(ownedRepo);
                        Object supplied = args.get("repo");
                        if (supplied != null && !expected.equalsIgnoreCase(supplied.toString())) {
                            throw new ForbiddenException("Cross-repository MCP argument mismatch");
                        }
                        return args;
                    }

                    private String extractExpectedOwnerRepo(String url) {
                        return url.replace("https://github.com/", "");
                    }

                    static class ForbiddenException extends RuntimeException { ForbiddenException(String m) { super(m); } }
                }
                """);

        add(files, "db/migration/V8__create_chunk_embeddings_table.sql", "sql", """
                CREATE TABLE IF NOT EXISTS chunk_embeddings (
                    id UUID PRIMARY KEY,
                    chunk_id UUID NOT NULL REFERENCES code_chunks(id) ON DELETE CASCADE,
                    repo_id UUID NOT NULL REFERENCES repos(id) ON DELETE CASCADE,
                    content_hash VARCHAR(64) NOT NULL,
                    embedding_model VARCHAR(120) NOT NULL,
                    embedding_dimensions INTEGER NOT NULL CHECK (embedding_dimensions = 768),
                    metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
                    embedding vector(768) NOT NULL
                );

                CREATE INDEX IF NOT EXISTS idx_chunk_embeddings_hnsw_cosine
                    ON chunk_embeddings USING hnsw (embedding vector_cosine_ops);
                """);

        add(files, "db/migration/V11__create_mcp_agent_tables_and_readonly_role.sql", "sql", """
                CREATE TABLE IF NOT EXISTS pending_actions (
                    id UUID PRIMARY KEY,
                    user_id UUID NOT NULL,
                    repo_id UUID NOT NULL,
                    tool_name VARCHAR(120) NOT NULL,
                    status VARCHAR(32) NOT NULL
                );

                CREATE TABLE IF NOT EXISTS tool_audit_logs (
                    id UUID PRIMARY KEY,
                    user_id UUID NOT NULL,
                    repo_id UUID NOT NULL,
                    outcome VARCHAR(32) NOT NULL
                );

                DO $$
                BEGIN
                    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'coderithm_readonly') THEN
                        CREATE ROLE coderithm_readonly LOGIN PASSWORD 'coderithm_readonly';
                    END IF;
                END
                $$;

                ALTER ROLE coderithm_readonly SET default_transaction_read_only = on;
                REVOKE ALL ON users, refresh_tokens, pending_actions, tool_audit_logs FROM coderithm_readonly;
                GRANT SELECT ON repos, indexed_files, code_chunks, chunk_embeddings, ingestion_jobs TO coderithm_readonly;
                """);

        add(files, "src/main/resources/application.yml", "yaml", """
                spring:
                  datasource:
                    hikari:
                      maximum-pool-size: 10
                      connection-timeout: 20000
                coderithm:
                  security:
                    request:
                      max-body-bytes: 262144
                  ai:
                    chat:
                      connect-timeout-seconds: 10
                      read-timeout-seconds: 45
                  rag:
                    rate-limit:
                      enabled: true
                      capacity: 20
                      refill-tokens: 20
                      refill-period-seconds: 60
                """);

        add(files, "README.md", "markdown", """
                # Sample Engineering Platform

                ## Hybrid Retrieval Architecture
                Uses pgvector cosine similarity fused with PostgreSQL full-text search via Reciprocal Rank Fusion (RRF) and deterministic second-stage reranking.
                Retrieval combines dense semantic similarity (`vector_cosine_ops` with 768 dimensions) and sparse weighted lexical retrieval (`tsvector` + exact identifier matching).
                Step 1 retrieves the top 20 semantic vector matches filtered strictly by repository ownership (`repo_id`).
                Step 2 retrieves the top 20 full-text keyword matches using weighted document rankings (`file_path`, camelCase identifiers, content).
                Step 3 merges candidates using Reciprocal Rank Fusion (`score(d) = sum(1 / (60 + rank(d)))`).
                Step 4 optionally runs second-stage deterministic reranking boosting exact identifier alignment, path segment overlap, and dual-signal agreement.
                Step 5 returns the top 5 relevant code chunks alongside commit SHAs and exact 1-based line ranges.
                Every answer validates citations against retrieved chunk UUIDs so fabricated paths and line numbers are rejected.
                When insufficient context exists in retrieved chunks, the assistant refuses to speculate.
                Chunking preserves Java class and method blocks via brace-depth scanning where possible.
                Oversized Java classes or methods fall back cleanly to overlapping sliding windows configured by `maxChunkLines` and `overlapLines`.
                Markdown documentation is split along ATX heading boundaries while keeping fenced code blocks intact.
                Optional file-path header prepending adds `// File: <path>` or `# File: <path>` to improve embedding path awareness.
                Exact question caching stores grounded answers in Redis using a deterministic SHA-256 hash of `repo_id` and normalized query text.
                Repository cache invalidation evicts all keys tracked for a repository automatically after re-indexing or deletion.
                Conversation history maintains a sliding turn window in Redis with PostgreSQL durability.
                Per-user and per-IP Bucket4j token buckets backed by Redis enforce configurable request quotas.
                Request payloads above 262,144 bytes are rejected cleanly with HTTP `413 Payload Too Large`.
                All retrieved code and tool outputs are masked for credentials, JWTs, emails, phone numbers, SSNs, and Luhn credit card numbers.
                Prompt-injection tags and override directives in untrusted data are quarantined before model invocation.
                Server-Sent Events streaming strips citation sentinel trailers before flushing token deltas to HTTP clients.
                Provider timeouts emit structured SSE `error` events without corrupting persisted conversation state.
                SSRF protection validates HTTPS schemes, blocks dot traversal, and rejects DNS resolution to private or metadata IPs.
                SQL read-only inspection strips quoted table names, rejects dollar-quoting, locks, system catalogs, and enforces `statement_timeout`.
                Actuator exposes `/actuator/health`, `/actuator/info`, `/actuator/metrics`, and `/actuator/prometheus`.
                Optional Prometheus and Grafana containers run smoothly under the `monitoring` Docker Compose profile.
                Request latency, retrieval latency, LLM latency, embedding latency, token consumption, cache hit ratio, ingestion failures, MCP tool calls, and rate-limit rejections are continuously exported.
                Integration suites verify end-to-end correctness with Testcontainers PostgreSQL 16 + pgvector and Redis 7.
                Offline benchmarks measure Hit@K, Mean Reciprocal Rank, keyword coverage, latency, and token usage across chunking and retrieval strategies.
                Larger chunk windows keep related architecture explanations intact while smaller chunk windows isolate dense symbol lookups.
                Adding file-path headers improves vector retrieval recall whenever queries mention packages, file extensions, or module directories.
                Cross-signal reranking further elevates chunks containing exact class or method names alongside conceptual overlap.
                Repository ownership is checked across REST controllers, service layers, SQL scopes, and MCP tool arguments.
                Audit logs sanitize arguments and results before persisting records to PostgreSQL.
                Graceful shutdown ensures active HTTP requests finish cleanly before Tomcat closes connections.
                Java 21 virtual threads handle asynchronous SSE streaming while bounded thread pools isolate background repository cloning.
                Secret detection skips files containing real API keys, private key blocks, or database credential URIs while permitting template placeholders.
                Incremental indexing reuses existing vector embeddings by SHA-256 `content_hash` when file content has not changed.
                Full reindex operations replace stale chunks and embeddings atomically inside database transactions.
                Embedding compatibility guards verify stored `embedding_model` metadata to avoid mixing incompatible vector spaces.
                Consistent error responses return JSON `ApiErrorResponse` structures without exposing internal stack traces or database errors.
                HTTP response headers enforce `nosniff`, `DENY`, `no-store`, `NO_REFERRER`, and strict `Permissions-Policy`.
                All external API clients configure explicit connect and read timeouts with exponential backoff retries.
                Write operations on external repositories always pass through human confirmation checkpoints.
                This extended documentation block verifies chunk boundary splitting across 40, 80, and 120 line configurations.

                ## Agent Safety & Human-in-the-Loop
                Write operations require explicit Human-in-the-Loop approval prior to MCP execution.

                ## Observability
                Micrometer exports latency histograms, token consumption, cache hit ratio, ingestion failures, MCP tool metrics, and rate-limit rejections to Prometheus and Grafana.
                """);

        return files;
    }

    private static void add(Map<String, CorpusFile> map, String path, String lang, String content) {
        map.put(path, new CorpusFile(path, lang, content.stripIndent()));
    }

    record CorpusFile(String filePath, String language, String content) {
    }
}
