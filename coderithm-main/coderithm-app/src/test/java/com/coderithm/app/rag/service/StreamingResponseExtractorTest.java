package com.coderithm.app.rag.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StreamingResponseExtractorTest {

    @Test
    void streamsAnswerTokensWhileHoldingAndParsingSplitCitationMarkers() {
        List<String> emitted = new ArrayList<>();
        StreamingResponseExtractor extractor = new StreamingResponseExtractor(emitted::add);

        String full = "JwtAuthenticationFilter verifies bearer tokens.\n"
                + "[[CODERITHM_CITATIONS]]{\"sufficientContext\":true,\"citedChunkIds\":[\"11111111-1111-1111-1111-111111111111\"]}[[/CODERITHM_CITATIONS]]";

        // Split deliberately inside "[[CODERITHM_CITATIONS]]"
        List<String> slices = List.of(
                full.substring(0, 20),
                full.substring(20, 56),
                full.substring(56, 65),
                full.substring(65, 95),
                full.substring(95)
        );
        slices.forEach(extractor::accept);
        StreamingResponseExtractor.ExtractedResult result = extractor.finish();

        String streamed = String.join("", emitted);
        assertThat(streamed).doesNotContain("CODERITHM_CITATIONS");
        assertThat(streamed.trim()).isEqualTo("JwtAuthenticationFilter verifies bearer tokens.");
        assertThat(result.answer()).isEqualTo("JwtAuthenticationFilter verifies bearer tokens.");
        assertThat(result.metadataJson())
                .isEqualTo("{\"sufficientContext\":true,\"citedChunkIds\":[\"11111111-1111-1111-1111-111111111111\"]}");
    }

    @Test
    void flushesPlainTextWhenNoCitationMarkerWasEmitted() {
        List<String> emitted = new ArrayList<>();
        StreamingResponseExtractor extractor = new StreamingResponseExtractor(emitted::add);

        extractor.accept("Partial [text] without sentinel");
        StreamingResponseExtractor.ExtractedResult result = extractor.finish();

        assertThat(String.join("", emitted)).isEqualTo("Partial [text] without sentinel");
        assertThat(result.answer()).isEqualTo("Partial [text] without sentinel");
        assertThat(result.metadataJson()).isNull();
    }
}
