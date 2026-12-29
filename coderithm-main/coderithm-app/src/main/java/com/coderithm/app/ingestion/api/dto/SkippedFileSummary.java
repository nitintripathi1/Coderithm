package com.coderithm.app.ingestion.api.dto;

import com.coderithm.app.ingestion.domain.SkippedFileRecord;

public record SkippedFileSummary(
        String filePath,
        String reason,
        String category
) {
    public static SkippedFileSummary from(SkippedFileRecord record) {
        return new SkippedFileSummary(record.getFilePath(), record.getReason(), record.getCategory());
    }
}
