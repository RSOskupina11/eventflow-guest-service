package com.eventflow.guest.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.cloud.context.config.annotation.RefreshScope;
import org.springframework.stereotype.Component;
import org.springframework.validation.annotation.Validated;

/**
 * Runtime-refreshable operational configuration for Guest Service.
 */
@Component
@RefreshScope
@Validated
@ConfigurationProperties(prefix = "app.guests")
public class GuestDynamicProperties {

    @Min(1)
    @Max(50000)
    private int maxGuestsPerEvent = 500;

    private boolean csvImportEnabled = true;

    @Min(1)
    @Max(10000)
    private int csvMaxRows = 200;

    @Min(1024)
    @Max(10485760)
    private long csvMaxFileSizeBytes = 1048576L;

    @Min(1)
    @Max(100)
    private int defaultPageSize = 20;

    @Min(1)
    @Max(500)
    private int maxPageSize = 100;

    public int getMaxGuestsPerEvent() {
        return maxGuestsPerEvent;
    }

    public void setMaxGuestsPerEvent(int maxGuestsPerEvent) {
        this.maxGuestsPerEvent = maxGuestsPerEvent;
    }

    public boolean isCsvImportEnabled() {
        return csvImportEnabled;
    }

    public void setCsvImportEnabled(boolean csvImportEnabled) {
        this.csvImportEnabled = csvImportEnabled;
    }

    public int getCsvMaxRows() {
        return csvMaxRows;
    }

    public void setCsvMaxRows(int csvMaxRows) {
        this.csvMaxRows = csvMaxRows;
    }

    public long getCsvMaxFileSizeBytes() {
        return csvMaxFileSizeBytes;
    }

    public void setCsvMaxFileSizeBytes(long csvMaxFileSizeBytes) {
        this.csvMaxFileSizeBytes = csvMaxFileSizeBytes;
    }

    public int getDefaultPageSize() {
        return defaultPageSize;
    }

    public void setDefaultPageSize(int defaultPageSize) {
        this.defaultPageSize = defaultPageSize;
    }

    public int getMaxPageSize() {
        return maxPageSize;
    }

    public void setMaxPageSize(int maxPageSize) {
        this.maxPageSize = maxPageSize;
    }
}
