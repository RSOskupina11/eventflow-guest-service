package com.eventflow.guest.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.eventflow.guest.client.EventOwnershipClient;
import com.eventflow.guest.client.EventOwnershipDto;
import com.eventflow.guest.config.GuestSettings;
import com.eventflow.guest.config.TestSettings;
import com.eventflow.etcd.config.ConfigurationProvider;
import java.util.Map;
import com.eventflow.guest.domain.AttendanceStatus;
import com.eventflow.guest.domain.GuestEntity;
import com.eventflow.guest.domain.RsvpStatus;
import com.eventflow.guest.repository.GuestRepository;
import com.eventflow.guest.web.dto.CreateGuestRequest;
import com.eventflow.guest.web.dto.CsvImportResponse;
import com.eventflow.guest.web.dto.GuestResponse;
import com.eventflow.guest.web.dto.GuestStatsResponse;
import com.eventflow.guest.web.dto.UpdateGuestRequest;
import com.eventflow.guest.web.error.CsvImportDisabledException;
import com.eventflow.guest.web.error.DuplicateGuestException;
import com.eventflow.guest.web.error.GuestNotFoundException;
import com.eventflow.guest.web.error.GuestQuotaExceededException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

@ExtendWith(MockitoExtension.class)
class GuestServiceTest {

    @Mock
    private GuestRepository guestRepository;

    @Mock
    private EventOwnershipClient eventOwnershipClient;

    private ConfigurationProvider provider;
    private GuestService guestService;

    private final UUID organizerId = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();
    private final String token = "test-token";

    @BeforeEach
    void setUp() {
        provider = TestSettings.provider();
        GuestSettings settings = TestSettings.guest(provider);
        guestService = new GuestService(
                guestRepository,
                eventOwnershipClient,
                new GuestCsvParser(),
                new GuestMapper(),
                settings
        );
    }

    private void stubOwnedEvent() {
        when(eventOwnershipClient.verifyOwnership(eventId, organizerId, token))
                .thenReturn(new EventOwnershipDto(eventId, organizerId, "Conf", "Hall", OffsetDateTime.now(ZoneOffset.UTC), "ACTIVE", true));
    }

    @Test
    void addGuestVerifiesOwnershipAndPersistsNormalizedEmail() {
        stubOwnedEvent();
        when(guestRepository.existsByEventIdAndNormalizedEmail(eventId, "ana@example.com")).thenReturn(false);
        when(guestRepository.countByEventId(eventId)).thenReturn(0L);
        when(guestRepository.save(any(GuestEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        GuestResponse created = guestService.addGuest(
                organizerId, token, eventId, new CreateGuestRequest("  Ana@Example.com ", " Ana ", null)
        );

        assertThat(created.eventId()).isEqualTo(eventId);
        assertThat(created.email()).isEqualTo("Ana@Example.com");
        assertThat(created.rsvpStatus()).isEqualTo(RsvpStatus.PENDING);
        assertThat(created.attendanceStatus()).isEqualTo(AttendanceStatus.NOT_CHECKED_IN);
    }

    @Test
    void addGuestRejectsDuplicateNormalizedEmail() {
        stubOwnedEvent();
        when(guestRepository.existsByEventIdAndNormalizedEmail(eventId, "ana@example.com")).thenReturn(true);

        assertThatThrownBy(() -> guestService.addGuest(
                organizerId, token, eventId, new CreateGuestRequest("ANA@EXAMPLE.COM", "Ana", null)
        )).isInstanceOf(DuplicateGuestException.class);
    }

    @Test
    void addGuestRejectsWhenEventQuotaExceeded() {
        stubOwnedEvent();
        provider.update(Map.of("app.guests.max-guests-per-event", "3"));
        when(guestRepository.existsByEventIdAndNormalizedEmail(eventId, "new@example.com")).thenReturn(false);
        when(guestRepository.countByEventId(eventId)).thenReturn(3L);

        assertThatThrownBy(() -> guestService.addGuest(
                organizerId, token, eventId, new CreateGuestRequest("new@example.com", "New", null)
        )).isInstanceOf(GuestQuotaExceededException.class);
    }

    @Test
    void updateGuestTracksRsvpAndCheckInTimestamps() {
        stubOwnedEvent();
        UUID guestId = UUID.randomUUID();
        GuestEntity entity = new GuestEntity(guestId, eventId, "ana@example.com", "Ana", null);
        when(guestRepository.findByIdAndEventId(guestId, eventId)).thenReturn(Optional.of(entity));
        when(guestRepository.save(any(GuestEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        GuestResponse updated = guestService.updateGuest(
                organizerId, token, eventId, guestId,
                new UpdateGuestRequest(null, null, RsvpStatus.CONFIRMED, AttendanceStatus.CHECKED_IN, "At desk 1")
        );

        assertThat(updated.rsvpStatus()).isEqualTo(RsvpStatus.CONFIRMED);
        assertThat(updated.rsvpRespondedAt()).isNotNull();
        assertThat(updated.attendanceStatus()).isEqualTo(AttendanceStatus.CHECKED_IN);
        assertThat(updated.checkedInAt()).isNotNull();
    }

    @Test
    void getGuestRejectsGuestBelongingToDifferentEvent() {
        stubOwnedEvent();
        UUID guestId = UUID.randomUUID();
        when(guestRepository.findByIdAndEventId(guestId, eventId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> guestService.getGuest(organizerId, token, eventId, guestId))
                .isInstanceOf(GuestNotFoundException.class);
    }

    @Test
    void getStatsAggregatesRsvpAndAttendanceCounts() {
        stubOwnedEvent();
        when(guestRepository.countGroupedByRsvpStatus(eventId)).thenReturn(List.of(
                new Object[]{RsvpStatus.PENDING, 3L},
                new Object[]{RsvpStatus.CONFIRMED, 5L},
                new Object[]{RsvpStatus.DECLINED, 1L}
        ));
        when(guestRepository.countGroupedByAttendanceStatus(eventId)).thenReturn(List.of(
                new Object[]{AttendanceStatus.NOT_CHECKED_IN, 5L},
                new Object[]{AttendanceStatus.CHECKED_IN, 4L}
        ));

        GuestStatsResponse stats = guestService.getGuestStats(organizerId, token, eventId);

        assertThat(stats.totalGuests()).isEqualTo(9L);
        assertThat(stats.confirmedRsvp()).isEqualTo(5L);
        assertThat(stats.checkedIn()).isEqualTo(4L);
    }

    @Test
    void csvImportDeduplicatesInFileAndExistingDatabaseGuests() {
        stubOwnedEvent();
        String csv = "email,fullName\n"
                + "existing@example.com,Existing\n"
                + "fresh@example.com,Fresh User\n"
                + "FRESH@example.com,Duplicate In File\n"
                + "bad-email,Invalid\n";
        MockMultipartFile file = new MockMultipartFile("file", "guests.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        when(guestRepository.findNormalizedEmailsByEventIdAndNormalizedEmailIn(eq(eventId), anyCollection()))
                .thenReturn(Set.of("existing@example.com"));
        when(guestRepository.countByEventId(eventId)).thenReturn(1L);

        CsvImportResponse response = guestService.importGuestsCsv(organizerId, token, eventId, file);

        assertThat(response.totalRowsProcessed()).isEqualTo(4);
        assertThat(response.importedCount()).isEqualTo(1);
        assertThat(response.skippedDuplicateCount()).isEqualTo(2);
        assertThat(response.invalidRowCount()).isEqualTo(1);
        verify(guestRepository).saveAll(any());
    }

    @Test
    void csvImportFailsWhenDynamicFlagDisabled() {
        provider.update(Map.of("app.guests.csv-import-enabled", "false"));
        MockMultipartFile file = new MockMultipartFile("file", "guests.csv", "text/csv", "a@example.com".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> guestService.importGuestsCsv(organizerId, token, eventId, file))
                .isInstanceOf(CsvImportDisabledException.class);
    }
}
