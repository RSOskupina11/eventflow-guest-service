package com.eventflow.guest.config;

import com.eventflow.etcd.config.ConfigurationProvider;
import com.eventflow.etcd.config.DynamicProperty;
import com.eventflow.etcd.config.DynamicSchema;
import com.eventflow.etcd.config.ServiceSettings;
import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonIgnore;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Component;

@Component
@JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.NONE,
        getterVisibility = JsonAutoDetect.Visibility.NONE, isGetterVisibility = JsonAutoDetect.Visibility.NONE)
public class GuestSettings extends ServiceSettings {
    private static final DynamicProperty<Integer> MAX_GUESTS_PER_EVENT =
            DynamicProperty.integer("app.guests.max-guests-per-event", 1, 50000);
    private static final DynamicProperty<Boolean> CSV_IMPORT_ENABLED =
            DynamicProperty.flag("app.guests.csv-import-enabled");
    private static final DynamicProperty<Integer> CSV_MAX_ROWS =
            DynamicProperty.integer("app.guests.csv-max-rows", 1, 10000);
    private static final DynamicProperty<Long> CSV_MAX_FILE_SIZE_BYTES =
            DynamicProperty.longNumber("app.guests.csv-max-file-size-bytes", 1024, 10485760);
    private static final DynamicProperty<Integer> DEFAULT_PAGE_SIZE =
            DynamicProperty.integer("app.guests.default-page-size", 1, 100);
    private static final DynamicProperty<Integer> MAX_PAGE_SIZE =
            DynamicProperty.integer("app.guests.max-page-size", 1, 500);

    public GuestSettings(ConfigurationProvider configuration) {
        super(configuration);
    }

    public String getEventServiceBaseUrl() {
        String url = getProperty("app.event-service.base-url", String.class);
        if (url.isBlank()) throw new IllegalArgumentException("Blank property: app.event-service.base-url");
        return url;
    }

    @Bean
    public static DynamicSchema dynamicSchema() {
        return DynamicSchema.of(MAX_GUESTS_PER_EVENT,
                CSV_IMPORT_ENABLED,
                CSV_MAX_ROWS,
                CSV_MAX_FILE_SIZE_BYTES,
                DEFAULT_PAGE_SIZE,
                MAX_PAGE_SIZE);
    }

    public record Snapshot(
            int maxGuestsPerEvent,
            boolean csvImportEnabled,
            int csvMaxRows,
            long csvMaxFileSizeBytes,
            int defaultPageSize,
            int maxPageSize) {}

    public Snapshot snapshot() {
        var current = getDynamic();
        return new Snapshot(
                current.get(MAX_GUESTS_PER_EVENT),
                current.get(CSV_IMPORT_ENABLED),
                current.get(CSV_MAX_ROWS),
                current.get(CSV_MAX_FILE_SIZE_BYTES),
                current.get(DEFAULT_PAGE_SIZE),
                current.get(MAX_PAGE_SIZE));
    }

    public int getMaxGuestsPerEvent() {
        return getDynamic(MAX_GUESTS_PER_EVENT);
    }

    public boolean isCsvImportEnabled() {
        return getDynamic(CSV_IMPORT_ENABLED);
    }

    public int getCsvMaxRows() {
        return getDynamic(CSV_MAX_ROWS);
    }

    public long getCsvMaxFileSizeBytes() {
        return getDynamic(CSV_MAX_FILE_SIZE_BYTES);
    }

    public int getDefaultPageSize() {
        return getDynamic(DEFAULT_PAGE_SIZE);
    }

    public int getMaxPageSize() {
        return getDynamic(MAX_PAGE_SIZE);
    }

    public String getJwksUri() {
        String key = "app.security.jwt.jwks-uri";
        String value = getProperty(key, String.class);
        if (value.isBlank()) throw new IllegalArgumentException("Blank property: " + key);
        return value;
    }

    public String getJwtIssuer() {
        String key = "app.security.jwt.issuer";
        String value = getProperty(key, String.class);
        if (value.isBlank()) throw new IllegalArgumentException("Blank property: " + key);
        return value;
    }

    public String getJwtAudience() {
        String key = "app.security.jwt.audience";
        String value = getProperty(key, String.class);
        if (value.isBlank()) throw new IllegalArgumentException("Blank property: " + key);
        return value;
    }

    public boolean isApiDocsEnabled() {
        return getProperty("springdoc.api-docs.enabled", Boolean.class);
    }

    @JsonIgnore
    public String getDatabasePassword() {
        return getProperty("spring.datasource.password", String.class);
    }
}
