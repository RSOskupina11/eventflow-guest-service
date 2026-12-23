package com.eventflow.guest.config;

import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GuestSettingsTest {
    @Test
    void appliesOnlyValidSnapshots() {
        var provider = TestSettings.provider();
        var properties = TestSettings.guest(provider);
        assertTrue(properties.isCsvImportEnabled());
        provider.update(Map.of("app.guests.csv-import-enabled", "false"));
        assertFalse(properties.isCsvImportEnabled());
        assertThrows(IllegalArgumentException.class,
                () -> provider.update(Map.of("app.guests.csv-import-enabled", "invalid")));
        assertThrows(IllegalArgumentException.class,
                () -> provider.update(Map.of("app.guests.max-guests-per-event", "50001")));
        assertThrows(IllegalArgumentException.class,
                () -> provider.update(Map.of("app.guests.csv-max-rows", "10001")));
        assertThrows(IllegalArgumentException.class,
                () -> provider.update(Map.of("app.guests.csv-max-file-size-bytes", "10485761")));
        assertThrows(IllegalArgumentException.class,
                () -> provider.update(Map.of("app.guests.default-page-size", "101")));
        assertThrows(IllegalArgumentException.class,
                () -> provider.update(Map.of("app.guests.max-page-size", "501")));
        assertFalse(properties.isCsvImportEnabled());
        provider.update(Map.of());
        assertTrue(properties.isCsvImportEnabled());
    }

    @Test
    void capturedSnapshotSurvivesLaterChanges() {
        var provider = TestSettings.provider();
        var properties = TestSettings.guest(provider);
        var before = properties.snapshot();
        provider.update(Map.of(
                "app.guests.csv-max-file-size-bytes", "2048",
                "app.guests.default-page-size", "10",
                "app.guests.max-page-size", "30",
                "app.guests.csv-max-rows", "80",
                "app.guests.max-guests-per-event", "250"));
        var after = properties.snapshot();
        assertEquals(20, before.defaultPageSize());
        assertEquals(100, before.maxPageSize());
        assertEquals(10, after.defaultPageSize());
        assertEquals(30, after.maxPageSize());
        assertEquals(10, properties.getDefaultPageSize());
        assertEquals(30, properties.getMaxPageSize());
        assertEquals(80, properties.getCsvMaxRows());
        assertEquals(250, properties.getMaxGuestsPerEvent());
        assertEquals(2048L, properties.getCsvMaxFileSizeBytes());
        assertEquals(1048576L, before.csvMaxFileSizeBytes());
        assertEquals(2048L, after.csvMaxFileSizeBytes());
        assertEquals(200, provider.getProperty("app.guests.csv-max-rows", Integer.class).intValue());
        assertEquals(200, before.csvMaxRows());
        assertEquals(500, before.maxGuestsPerEvent());
        assertEquals(80, after.csvMaxRows());
        assertEquals(250, after.maxGuestsPerEvent());
    }
}
