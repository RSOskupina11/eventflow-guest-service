package com.eventflow.guest.service;

import com.eventflow.guest.domain.GuestEntity;
import com.eventflow.guest.web.dto.CsvImportResponse;
import com.eventflow.guest.web.error.InvalidCsvException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Component;

/**
 * Bounded RFC-4180 CSV parser supporting both headered CSV files
 * (email, fullName/name/firstName+lastName, notes) and headerless email lists.
 */
@Component
public class GuestCsvParser {

    private static final Pattern EMAIL_PATTERN = Pattern.compile(
            "^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+$"
    );
    private static final int MAX_EMAIL_LENGTH = 320;
    private static final int MAX_NAME_LENGTH = 200;
    private static final int MAX_NOTES_LENGTH = 500;

    public ParsedCsvResult parse(InputStream inputStream, int maxRows) {
        List<ParsedGuestRow> validRows = new ArrayList<>();
        List<CsvImportResponse.RowError> errors = new ArrayList<>();
        int totalProcessed = 0;

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8));
             CSVParser parser = CSVFormat.DEFAULT.builder()
                     .setIgnoreEmptyLines(true)
                     .setTrim(true)
                     .setIgnoreSurroundingSpaces(true)
                     .get()
                     .parse(reader)) {

            Map<String, Integer> headerIndices = null;
            boolean checkedFirstRow = false;

            for (CSVRecord record : parser) {
                if (record.size() == 0) {
                    continue;
                }
                String firstCell = stripBom(record.get(0));
                if (!checkedFirstRow) {
                    checkedFirstRow = true;
                    Map<String, Integer> detected = detectHeaderRow(record, firstCell);
                    if (detected != null) {
                        headerIndices = detected;
                        continue;
                    }
                }

                totalProcessed++;
                if (totalProcessed > maxRows) {
                    throw new InvalidCsvException("CSV exceeds maximum allowed rows (" + maxRows + ")");
                }

                int rowNum = (int) record.getRecordNumber();
                String rawEmail = extractEmail(record, headerIndices, firstCell);
                if (rawEmail == null || rawEmail.isBlank()) {
                    errors.add(new CsvImportResponse.RowError(rowNum, "", "Email is blank"));
                    continue;
                }
                if (rawEmail.length() > MAX_EMAIL_LENGTH || !EMAIL_PATTERN.matcher(rawEmail).matches()) {
                    errors.add(new CsvImportResponse.RowError(rowNum, rawEmail, "Invalid email format"));
                    continue;
                }

                String fullName = extractFullName(record, headerIndices);
                if (fullName != null && fullName.length() > MAX_NAME_LENGTH) {
                    errors.add(new CsvImportResponse.RowError(rowNum, rawEmail, "Full name exceeds 200 characters"));
                    continue;
                }

                String notes = extractNotes(record, headerIndices);
                if (notes != null && notes.length() > MAX_NOTES_LENGTH) {
                    errors.add(new CsvImportResponse.RowError(rowNum, rawEmail, "Notes exceed 500 characters"));
                    continue;
                }

                validRows.add(new ParsedGuestRow(
                        rowNum,
                        rawEmail.trim(),
                        GuestEntity.normalizeEmail(rawEmail),
                        fullName,
                        notes
                ));
            }
        } catch (InvalidCsvException ex) {
            throw ex;
        } catch (IOException | IllegalArgumentException ex) {
            throw new InvalidCsvException("Failed to parse CSV file: " + ex.getMessage());
        }

        return new ParsedCsvResult(totalProcessed, validRows, errors);
    }

    private Map<String, Integer> detectHeaderRow(CSVRecord record, String firstCell) {
        Map<String, Integer> map = new HashMap<>();
        boolean hasEmailHeader = false;
        for (int i = 0; i < record.size(); i++) {
            String cell = (i == 0 ? firstCell : record.get(i));
            String key = normalizeHeader(cell);
            if ("email".equals(key) || "emailaddress".equals(key) || "mail".equals(key)) {
                map.put("email", i);
                hasEmailHeader = true;
            } else if ("fullname".equals(key) || "name".equals(key)) {
                map.put("fullname", i);
            } else if ("firstname".equals(key)) {
                map.put("firstname", i);
            } else if ("lastname".equals(key)) {
                map.put("lastname", i);
            } else if ("notes".equals(key) || "note".equals(key)) {
                map.put("notes", i);
            }
        }
        return hasEmailHeader ? map : null;
    }

    private String extractEmail(CSVRecord record, Map<String, Integer> headers, String firstCell) {
        if (headers == null) {
            return firstCell;
        }
        Integer idx = headers.get("email");
        return idx != null && idx < record.size() ? record.get(idx) : null;
    }

    private String extractFullName(CSVRecord record, Map<String, Integer> headers) {
        if (headers == null) {
            return record.size() > 1 ? emptyToNull(record.get(1)) : null;
        }
        Integer fullIdx = headers.get("fullname");
        if (fullIdx != null && fullIdx < record.size()) {
            return emptyToNull(record.get(fullIdx));
        }
        String first = headers.containsKey("firstname") && headers.get("firstname") < record.size()
                ? record.get(headers.get("firstname")) : "";
        String last = headers.containsKey("lastname") && headers.get("lastname") < record.size()
                ? record.get(headers.get("lastname")) : "";
        return emptyToNull((first + " " + last).trim());
    }

    private String extractNotes(CSVRecord record, Map<String, Integer> headers) {
        if (headers == null) {
            return record.size() > 2 ? emptyToNull(record.get(2)) : null;
        }
        Integer notesIdx = headers.get("notes");
        return notesIdx != null && notesIdx < record.size() ? emptyToNull(record.get(notesIdx)) : null;
    }

    private String normalizeHeader(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[_\\-\\s]", "");
    }

    private String stripBom(String value) {
        if (value != null && !value.isEmpty() && value.charAt(0) == '\uFEFF') {
            return value.substring(1);
        }
        return value;
    }

    private String emptyToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    public record ParsedGuestRow(
            int rowNumber,
            String email,
            String normalizedEmail,
            String fullName,
            String notes
    ) {
    }

    public record ParsedCsvResult(
            int totalRowsProcessed,
            List<ParsedGuestRow> validRows,
            List<CsvImportResponse.RowError> errors
    ) {
    }
}
