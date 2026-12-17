package com.eventflow.guest.web.error;

public class CsvImportDisabledException extends RuntimeException {
    public CsvImportDisabledException() {
        super("CSV guest import is temporarily disabled by service configuration");
    }
}
