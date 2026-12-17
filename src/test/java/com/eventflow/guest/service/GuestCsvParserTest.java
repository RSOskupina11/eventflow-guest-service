package com.eventflow.guest.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eventflow.guest.web.error.InvalidCsvException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class GuestCsvParserTest {

    private final GuestCsvParser parser = new GuestCsvParser();

    @Test
    void parsesHeaderedCsvWithBomAndReportsInvalidRows() {
        String csv = "\uFEFFemail,fullName,notes\n"
                + "Ana.Novak@Example.com,Ana Novak,VIP\n"
                + "not-an-email,Bad User,\n"
                + "boris@example.com,Boris Kovač,\"Needs parking, early\"\n";

        GuestCsvParser.ParsedCsvResult result = parser.parse(
                new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), 50
        );

        assertThat(result.totalRowsProcessed()).isEqualTo(3);
        assertThat(result.validRows()).hasSize(2);
        assertThat(result.validRows().get(0).normalizedEmail()).isEqualTo("ana.novak@example.com");
        assertThat(result.validRows().get(1).notes()).isEqualTo("Needs parking, early");
        assertThat(result.errors()).hasSize(1);
        assertThat(result.errors().get(0).reason()).contains("Invalid email");
    }

    @Test
    void parsesHeaderlessEmailList() {
        String csv = "one@example.com,First Guest\ntwo@example.com\n";

        GuestCsvParser.ParsedCsvResult result = parser.parse(
                new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), 10
        );

        assertThat(result.totalRowsProcessed()).isEqualTo(2);
        assertThat(result.validRows()).hasSize(2);
        assertThat(result.validRows().get(0).fullName()).isEqualTo("First Guest");
        assertThat(result.validRows().get(1).fullName()).isNull();
    }

    @Test
    void rejectsCsvExceedingMaxRows() {
        String csv = "email\na@example.com\nb@example.com\nc@example.com\n";

        assertThatThrownBy(() -> parser.parse(new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)), 2))
                .isInstanceOf(InvalidCsvException.class)
                .hasMessageContaining("maximum allowed rows");
    }
}
