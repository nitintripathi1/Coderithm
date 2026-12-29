package com.coderithm.app.rag;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DeterministicTestChatModel implements ChatModel {

    private static final Pattern CHUNK_PATTERN = Pattern.compile(
            "<chunk id=\"([^\"]+)\" file_path=\"([^\"]+)\" start_line=\"(\\d+)\" end_line=\"(\\d+)\"[^>]*>\\R([\\s\\S]*?)\\R</chunk>");
    private static final Pattern WORD_PATTERN = Pattern.compile("[A-Za-z0-9_.-]{3,}");
    private static final Set<String> QUESTION_STOP_WORDS = Set.of(
            "what", "where", "when", "which", "how", "does", "the", "and", "for", "with",
            "that", "this", "are", "from", "into", "using", "use", "configured", "defined",
            "define", "class", "service", "method", "fields", "columns", "table", "file"
    );

    private final CopyOnWriteArrayList<Prompt> recordedPrompts = new CopyOnWriteArrayList<>();
    private final AtomicReference<RuntimeException> nextFailure = new AtomicReference<>();
    private final AtomicReference<Function<Prompt, String>> scriptedResponder = new AtomicReference<>();
    private final AtomicReference<Duration> nextStreamDelay = new AtomicReference<>();

    public void reset() {
        recordedPrompts.clear();
        nextFailure.set(null);
        scriptedResponder.set(null);
        nextStreamDelay.set(null);
    }

    public void failNextCallWith(RuntimeException exception) {
        nextFailure.set(exception);
    }

    public void delayNextStream(Duration delay) {
        nextStreamDelay.set(delay);
    }

    public void setScriptedResponder(Function<Prompt, String> responder) {
        scriptedResponder.set(responder);
    }

    public List<Prompt> recordedPrompts() {
        return List.copyOf(recordedPrompts);
    }

    @Override
    public ChatOptions getDefaultOptions() {
        return ToolCallingChatOptions.builder().build();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        recordedPrompts.add(prompt);

        RuntimeException failure = nextFailure.getAndSet(null);
        if (failure != null) {
            throw failure;
        }

        Function<Prompt, String> custom = scriptedResponder.getAndSet(null);
        if (custom != null) {
            return new ChatResponse(List.of(new Generation(new AssistantMessage(custom.apply(prompt)))));
        }

        if (prompt.getOptions() instanceof ToolCallingChatOptions toolOpts
                && toolOpts.getToolCallbacks() != null
                && !toolOpts.getToolCallbacks().isEmpty()) {
            String toolResultAnswer = executeToolCallingSimulation(prompt, toolOpts.getToolCallbacks());
            return new ChatResponse(List.of(new Generation(new AssistantMessage(toolResultAnswer))));
        }

        String rawJson = buildGroundedJson(prompt);
        return new ChatResponse(List.of(new Generation(new AssistantMessage(rawJson))));
    }

    private String executeToolCallingSimulation(Prompt prompt, List<ToolCallback> callbacks) {
        List<Message> instructions = prompt.getInstructions();
        String userPromptText = instructions.isEmpty() ? "" : instructions.getLast().getText();
        String userRequest = extractUserRequestSection(userPromptText);
        String lowerReq = userRequest.toLowerCase(Locale.ROOT);

        String targetRepo = extractGroup(userPromptText, Pattern.compile("Target repository: ([^\\s]+)"));
        String targetRepoId = extractGroup(userPromptText, Pattern.compile("\\(repoId=([^)]+)\\)"));

        Map<String, ToolCallback> byName = new java.util.LinkedHashMap<>();
        for (ToolCallback cb : callbacks) {
            byName.put(cb.getToolDefinition().name(), cb);
        }

        List<String> toolSummaries = new ArrayList<>();
        if ((lowerReq.contains("open pr") || lowerReq.contains("list_open_prs") || lowerReq.contains("pull request"))
                && byName.containsKey("list_open_prs")) {
            String out = byName.get("list_open_prs").call("{\"repo\":\"" + targetRepo + "\"}");
            toolSummaries.add("list_open_prs: " + out);
        }
        Matcher prNumMatcher = Pattern.compile("pr\\s*#?(\\d+)", Pattern.CASE_INSENSITIVE).matcher(userRequest);
        if ((lowerReq.contains("get_pr_summary") || prNumMatcher.find()) && byName.containsKey("get_pr_summary")) {
            int prNum = prNumMatcher.hasMatch() ? Integer.parseInt(prNumMatcher.group(1)) : 42;
            String out = byName.get("get_pr_summary").call("{\"repo\":\"" + targetRepo + "\",\"number\":" + prNum + "}");
            toolSummaries.add("get_pr_summary: " + out);
        }
        if ((lowerReq.contains("search_issues") || lowerReq.contains("search issue")) && byName.containsKey("search_issues")) {
            String out = byName.get("search_issues").call("{\"repo\":\"" + targetRepo + "\",\"query\":\"JWT\"}");
            toolSummaries.add("search_issues: " + out);
        }
        if ((lowerReq.contains("repo_stats") || lowerReq.contains("stats") || lowerReq.contains("statistics"))
                && byName.containsKey("repo_stats")) {
            String out = byName.get("repo_stats").call("{\"repoId\":\"" + targetRepoId + "\"}");
            toolSummaries.add("repo_stats: " + out);
        }
        if ((lowerReq.contains("select ") || lowerReq.contains("run_readonly_sql") || lowerReq.contains("sql"))
                && byName.containsKey("run_readonly_sql")) {
            Matcher sqlMatcher = Pattern.compile("(SELECT\\s+[\\s\\S]+)$", Pattern.CASE_INSENSITIVE).matcher(userRequest);
            String query = sqlMatcher.find() ? sqlMatcher.group(1).trim() : "SELECT id, name, status FROM repos";
            String out = byName.get("run_readonly_sql").call("{\"query\":" + escapeJsonString(query) + "}");
            toolSummaries.add("run_readonly_sql: " + out);
        }
        if ((lowerReq.contains("create_issue") || lowerReq.contains("create issue")
                || lowerReq.contains("create an issue") || lowerReq.contains("open an issue")
                || lowerReq.contains("file an issue"))
                && byName.containsKey("create_issue")) {
            String out = byName.get("create_issue").call("{\"repo\":\"" + targetRepo
                    + "\",\"title\":\"Follow up issue\",\"body\":\"Proposed from agent request.\"}");
            toolSummaries.add("create_issue: " + out);
        }

        StringBuilder answer = new StringBuilder();
        GroundedMatch match = resolveGroundedMatch(prompt);
        if (!match.matched().isEmpty()) {
            answer.append(formatAnswer(match)).append("\n");
        }
        if (!toolSummaries.isEmpty()) {
            answer.append("MCP tool results: ").append(String.join(" | ", toolSummaries));
        } else if (answer.isEmpty()) {
            answer.append("Completed agent evaluation with no matching tool calls.");
        }

        if (!match.matched().isEmpty()) {
            answer.append("\n[[CODERITHM_CITATIONS]]{\"sufficientContext\":true,\"citedChunkIds\":")
                    .append(formatCitedIdsArray(match.matched()))
                    .append("}[[/CODERITHM_CITATIONS]]");
        }
        return answer.toString();
    }

    private String extractUserRequestSection(String text) {
        int idx = text.lastIndexOf("User request: ");
        if (idx >= 0) {
            return text.substring(idx + "User request: ".length()).trim();
        }
        return extractQuestion(text);
    }

    private String extractGroup(String text, Pattern pattern) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1) : "";
    }

    @Override
    public Flux<ChatResponse> stream(Prompt prompt) {
        recordedPrompts.add(prompt);

        RuntimeException failure = nextFailure.getAndSet(null);
        if (failure != null) {
            return Flux.error(failure);
        }

        Duration delay = nextStreamDelay.getAndSet(null);
        Function<Prompt, String> custom = scriptedResponder.getAndSet(null);
        String fullText = custom != null ? custom.apply(prompt) : buildStreamingText(prompt);

        List<String> deltas = splitIntoTestDeltas(fullText);
        Flux<ChatResponse> flux = Flux.fromIterable(deltas)
                .map(delta -> new ChatResponse(List.of(new Generation(new AssistantMessage(delta)))));
        if (delay != null && !delay.isZero() && !delay.isNegative()) {
            return flux.delayElements(delay);
        }
        return flux;
    }

    private String buildStreamingText(Prompt prompt) {
        GroundedMatch match = resolveGroundedMatch(prompt);
        if (match.matched().isEmpty()) {
            return "The retrieved repository context does not contain information to answer this question.\n"
                    + "[[CODERITHM_CITATIONS]]{\"sufficientContext\":false,\"citedChunkIds\":[]}[[/CODERITHM_CITATIONS]]";
        }
        String answer = formatAnswer(match);
        return answer + "\n[[CODERITHM_CITATIONS]]{\"sufficientContext\":true,\"citedChunkIds\":"
                + formatCitedIdsArray(match.matched()) + "}[[/CODERITHM_CITATIONS]]";
    }

    private List<String> splitIntoTestDeltas(String text) {
        // Deliberately slice across marker characters too to exercise lookahead buffering.
        List<String> deltas = new ArrayList<>();
        int step = 11;
        for (int i = 0; i < text.length(); i += step) {
            deltas.add(text.substring(i, Math.min(text.length(), i + step)));
        }
        return deltas;
    }

    private String buildGroundedJson(Prompt prompt) {
        GroundedMatch match = resolveGroundedMatch(prompt);
        if (match.matched().isEmpty()) {
            return """
                    {
                      "answer": "The retrieved repository context does not contain information to answer this question.",
                      "sufficientContext": false,
                      "citedChunkIds": []
                    }
                    """;
        }
        String answer = formatAnswer(match);
        return "{\"answer\":" + escapeJsonString(answer)
                + ",\"sufficientContext\":true,\"citedChunkIds\":" + formatCitedIdsArray(match.matched()) + "}";
    }

    private GroundedMatch resolveGroundedMatch(Prompt prompt) {
        List<Message> instructions = prompt.getInstructions();
        String userPromptText = instructions.isEmpty() ? "" : instructions.getLast().getText();

        String question = extractQuestion(userPromptText);
        List<ParsedChunk> chunks = parseChunks(userPromptText);
        List<String> queryTerms = extractSignificantTerms(question);

        // If user asked a follow-up pronoun question ("that entity", "it"), include prior turns' terms too
        if (queryTerms.size() <= 1) {
            for (Message msg : instructions) {
                if (msg.getMessageType() == MessageType.USER && !msg.getText().contains("<retrieved_context>")) {
                    queryTerms.addAll(extractSignificantTerms(msg.getText()));
                }
            }
        }

        List<ParsedChunk> matched = new ArrayList<>();
        for (ParsedChunk chunk : chunks) {
            String haystack = (chunk.filePath() + "\n" + chunk.content()).toLowerCase(Locale.ROOT);
            long hits = queryTerms.stream()
                    .filter(term -> haystack.contains(term.toLowerCase(Locale.ROOT)))
                    .count();
            if (hits > 0) {
                matched.add(chunk);
            }
        }

        long historyCount = instructions.stream()
                .filter(m -> m.getMessageType() == MessageType.USER || m.getMessageType() == MessageType.ASSISTANT)
                .count() - 1;
        return new GroundedMatch(matched, historyCount);
    }

    private String formatAnswer(GroundedMatch match) {
        ParsedChunk primary = match.matched().getFirst();
        String snippet = summarizeChunk(primary.content());
        StringBuilder answer = new StringBuilder();
        answer.append("Based on `").append(primary.filePath()).append("` (lines ")
                .append(primary.startLine()).append("-").append(primary.endLine()).append("): ")
                .append(snippet);
        if (match.historyCount() > 0) {
            answer.append(" (history turns considered: ").append(match.historyCount()).append(")");
        }
        return answer.toString();
    }

    private String formatCitedIdsArray(List<ParsedChunk> matched) {
        StringBuilder citedJson = new StringBuilder("[");
        int limit = Math.min(2, matched.size());
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                citedJson.append(",");
            }
            citedJson.append("\"").append(matched.get(i).id()).append("\"");
        }
        citedJson.append("]");
        return citedJson.toString();
    }

    private List<ParsedChunk> parseChunks(String text) {
        List<ParsedChunk> chunks = new ArrayList<>();
        Matcher matcher = CHUNK_PATTERN.matcher(text);
        while (matcher.find()) {
            chunks.add(new ParsedChunk(
                    matcher.group(1),
                    matcher.group(2),
                    Integer.parseInt(matcher.group(3)),
                    Integer.parseInt(matcher.group(4)),
                    matcher.group(5)));
        }
        return chunks;
    }

    private String extractQuestion(String userPromptText) {
        int idx = userPromptText.lastIndexOf("Question: ");
        if (idx < 0) {
            return userPromptText;
        }
        String tail = userPromptText.substring(idx + "Question: ".length());
        int respondIdx = tail.indexOf("\n\nRespond ONLY");
        int streamIdx = tail.indexOf("\n\nWrite your grounded answer");
        int end = -1;
        if (respondIdx >= 0 && streamIdx >= 0) {
            end = Math.min(respondIdx, streamIdx);
        } else {
            end = Math.max(respondIdx, streamIdx);
        }
        return end > 0 ? tail.substring(0, end).trim() : tail.trim();
    }

    private record GroundedMatch(List<ParsedChunk> matched, long historyCount) {
    }

    private List<String> extractSignificantTerms(String text) {
        Set<String> terms = new LinkedHashSet<>();
        Matcher matcher = WORD_PATTERN.matcher(text);
        while (matcher.find()) {
            String token = matcher.group();
            if (!QUESTION_STOP_WORDS.contains(token.toLowerCase(Locale.ROOT))) {
                terms.add(token);
            }
        }
        return new ArrayList<>(terms);
    }

    private String summarizeChunk(String content) {
        String singleLine = content.replaceAll("\\s+", " ").trim();
        return singleLine.length() > 1000 ? singleLine.substring(0, 1000) + "..." : singleLine;
    }

    private String escapeJsonString(String value) {
        return "\"" + value
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "") + "\"";
    }

    private record ParsedChunk(String id, String filePath, int startLine, int endLine, String content) {
    }
}
