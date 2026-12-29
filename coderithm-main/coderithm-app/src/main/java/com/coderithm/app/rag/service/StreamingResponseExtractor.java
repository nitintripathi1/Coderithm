package com.coderithm.app.rag.service;

import java.util.function.Consumer;

public class StreamingResponseExtractor {

    public static final String START_MARKER = "[[CODERITHM_CITATIONS]]";
    public static final String END_MARKER = "[[/CODERITHM_CITATIONS]]";

    private final Consumer<String> onAnswerToken;
    private final StringBuilder pending = new StringBuilder();
    private final StringBuilder answerAccumulator = new StringBuilder();
    private final StringBuilder metadataAccumulator = new StringBuilder();
    private boolean insideMetadata = false;

    public StreamingResponseExtractor(Consumer<String> onAnswerToken) {
        this.onAnswerToken = onAnswerToken;
    }

    public void accept(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        if (insideMetadata) {
            metadataAccumulator.append(delta);
            return;
        }

        pending.append(delta);
        int markerIndex = pending.indexOf(START_MARKER);
        if (markerIndex >= 0) {
            emitAnswerSlice(pending.substring(0, markerIndex));
            insideMetadata = true;
            metadataAccumulator.append(pending.substring(markerIndex));
            pending.setLength(0);
            return;
        }

        int holdBack = longestSuffixMatchingMarkerPrefix(pending);
        int flushLength = pending.length() - holdBack;
        if (flushLength > 0) {
            emitAnswerSlice(pending.substring(0, flushLength));
            pending.delete(0, flushLength);
        }
    }

    public ExtractedResult finish() {
        if (!insideMetadata && !pending.isEmpty()) {
            emitAnswerSlice(pending.toString());
            pending.setLength(0);
        }

        String metadataJson = null;
        if (!metadataAccumulator.isEmpty()) {
            String raw = metadataAccumulator.toString();
            int start = raw.indexOf(START_MARKER);
            if (start >= 0) {
                int contentStart = start + START_MARKER.length();
                int end = raw.indexOf(END_MARKER, contentStart);
                metadataJson = end >= 0
                        ? raw.substring(contentStart, end).trim()
                        : raw.substring(contentStart).trim();
            }
        }
        return new ExtractedResult(answerAccumulator.toString().trim(), metadataJson);
    }

    private void emitAnswerSlice(String slice) {
        if (slice == null || slice.isEmpty()) {
            return;
        }
        answerAccumulator.append(slice);
        onAnswerToken.accept(slice);
    }

    private int longestSuffixMatchingMarkerPrefix(CharSequence buffer) {
        int maxCheck = Math.min(buffer.length(), START_MARKER.length() - 1);
        for (int len = maxCheck; len >= 1; len--) {
            boolean matches = true;
            int offset = buffer.length() - len;
            for (int i = 0; i < len; i++) {
                if (buffer.charAt(offset + i) != START_MARKER.charAt(i)) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                return len;
            }
        }
        return 0;
    }

    public record ExtractedResult(String answer, String metadataJson) {
    }
}
