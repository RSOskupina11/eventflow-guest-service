package com.eventflow.guest.web.dto;

import java.util.List;

public record CsvImportResponse(
        int totalRowsProcessed,
        int importedCount,
        int skippedDuplicateCount,
        int invalidRowCount,
        List<RowError> errors
) {
    public record RowError(int rowNumber, String rawEmail, String reason) {
    }
}
