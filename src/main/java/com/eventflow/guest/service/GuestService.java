package com.eventflow.guest.service;

import com.eventflow.guest.client.EventOwnershipClient;
import com.eventflow.guest.config.GuestSettings;
import com.eventflow.guest.domain.AttendanceStatus;
import com.eventflow.guest.domain.GuestEntity;
import com.eventflow.guest.domain.RsvpStatus;
import com.eventflow.guest.repository.GuestRepository;
import com.eventflow.guest.web.dto.CreateGuestRequest;
import com.eventflow.guest.web.dto.CsvImportResponse;
import com.eventflow.guest.web.dto.GuestResponse;
import com.eventflow.guest.web.dto.GuestStatsResponse;
import com.eventflow.guest.web.dto.PageResponse;
import com.eventflow.guest.web.dto.UpdateGuestRequest;
import com.eventflow.guest.web.error.CsvImportDisabledException;
import com.eventflow.guest.web.error.DuplicateGuestException;
import com.eventflow.guest.web.error.GuestNotFoundException;
import com.eventflow.guest.web.error.GuestQuotaExceededException;
import com.eventflow.guest.web.error.InvalidCsvException;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
public class GuestService {

    private static final Logger log = LoggerFactory.getLogger(GuestService.class);

    private final GuestRepository guestRepository;
    private final EventOwnershipClient eventOwnershipClient;
    private final GuestCsvParser csvParser;
    private final GuestMapper guestMapper;
    private final GuestSettings guestSettings;

    public GuestService(
            GuestRepository guestRepository,
            EventOwnershipClient eventOwnershipClient,
            GuestCsvParser csvParser,
            GuestMapper guestMapper,
            GuestSettings guestSettings
    ) {
        this.guestRepository = guestRepository;
        this.eventOwnershipClient = eventOwnershipClient;
        this.csvParser = csvParser;
        this.guestMapper = guestMapper;
        this.guestSettings = guestSettings;
    }

    @Transactional
    public GuestResponse addGuest(
            UUID organizerId,
            String bearerToken,
            UUID eventId,
            CreateGuestRequest request
    ) {
        eventOwnershipClient.verifyOwnership(eventId, organizerId, bearerToken);

        String normalizedEmail = GuestEntity.normalizeEmail(request.email());
        if (guestRepository.existsByEventIdAndNormalizedEmail(eventId, normalizedEmail)) {
            throw new DuplicateGuestException(request.email().trim());
        }

        var settings = guestSettings.snapshot();
        int maxGuests = settings.maxGuestsPerEvent();
        if (guestRepository.countByEventId(eventId) >= maxGuests) {
            throw new GuestQuotaExceededException(maxGuests);
        }

        GuestEntity entity = new GuestEntity(
                UUID.randomUUID(),
                eventId,
                request.email().trim(),
                normalizeOptionalText(request.fullName()),
                normalizeOptionalText(request.notes())
        );
        GuestEntity saved = guestRepository.save(entity);
        log.info("Added guest id={} to eventId={}", saved.getId(), eventId);
        return guestMapper.toResponse(saved);
    }

    @Transactional(readOnly = true)
    public PageResponse<GuestResponse> listGuests(
            UUID organizerId,
            String bearerToken,
            UUID eventId,
            RsvpStatus rsvpStatus,
            AttendanceStatus attendanceStatus,
            String search,
            Integer page,
            Integer size
    ) {
        eventOwnershipClient.verifyOwnership(eventId, organizerId, bearerToken);

        int safePage = page == null ? 0 : Math.max(0, page);
        var settings = guestSettings.snapshot();
        int requestedSize = size == null ? settings.defaultPageSize() : size;
        if (requestedSize < 1) {
            throw new IllegalArgumentException("Page size must be at least 1");
        }
        int boundedSize = Math.min(requestedSize, settings.maxPageSize());

        Pageable pageable = PageRequest.of(
                safePage,
                boundedSize,
                Sort.by(Sort.Order.desc("createdAt"))
        );

        String searchPattern = (search == null || search.isBlank())
                ? null
                : "%" + search.trim().toLowerCase(Locale.ROOT) + "%";

        Page<GuestEntity> result = guestRepository.searchByEventId(
                eventId, rsvpStatus, attendanceStatus, searchPattern, pageable
        );
        return PageResponse.from(result.map(guestMapper::toResponse));
    }

    @Transactional(readOnly = true)
    public GuestResponse getGuest(UUID organizerId, String bearerToken, UUID eventId, UUID guestId) {
        eventOwnershipClient.verifyOwnership(eventId, organizerId, bearerToken);
        GuestEntity entity = requireGuestInEvent(guestId, eventId);
        return guestMapper.toResponse(entity);
    }

    @Transactional
    public GuestResponse updateGuest(
            UUID organizerId,
            String bearerToken,
            UUID eventId,
            UUID guestId,
            UpdateGuestRequest request
    ) {
        eventOwnershipClient.verifyOwnership(eventId, organizerId, bearerToken);
        GuestEntity entity = requireGuestInEvent(guestId, eventId);

        if (request.email() != null) {
            if (request.email().isBlank()) {
                throw new IllegalArgumentException("Guest email must not be blank");
            }
            String normalized = GuestEntity.normalizeEmail(request.email());
            if (!normalized.equals(entity.getNormalizedEmail())
                    && guestRepository.existsByEventIdAndNormalizedEmailAndIdNot(eventId, normalized, guestId)) {
                throw new DuplicateGuestException(request.email().trim());
            }
            entity.setEmail(request.email().trim());
        }
        if (request.fullName() != null) {
            entity.setFullName(normalizeOptionalText(request.fullName()));
        }
        if (request.notes() != null) {
            entity.setNotes(normalizeOptionalText(request.notes()));
        }
        if (request.rsvpStatus() != null && request.rsvpStatus() != entity.getRsvpStatus()) {
            entity.setRsvpStatus(request.rsvpStatus());
            entity.setRsvpRespondedAt(
                    request.rsvpStatus() == RsvpStatus.PENDING ? null : OffsetDateTime.now(ZoneOffset.UTC)
            );
        }
        if (request.attendanceStatus() != null && request.attendanceStatus() != entity.getAttendanceStatus()) {
            entity.setAttendanceStatus(request.attendanceStatus());
            entity.setCheckedInAt(
                    request.attendanceStatus() == AttendanceStatus.CHECKED_IN ? OffsetDateTime.now(ZoneOffset.UTC) : null
            );
        }

        GuestEntity saved = guestRepository.save(entity);
        log.info("Updated guest id={} in eventId={}", guestId, eventId);
        return guestMapper.toResponse(saved);
    }

    @Transactional
    public void removeGuest(UUID organizerId, String bearerToken, UUID eventId, UUID guestId) {
        eventOwnershipClient.verifyOwnership(eventId, organizerId, bearerToken);
        GuestEntity entity = requireGuestInEvent(guestId, eventId);
        guestRepository.delete(entity);
        log.info("Removed guest id={} from eventId={}", guestId, eventId);
    }

    @Transactional(readOnly = true)
    public GuestStatsResponse getGuestStats(UUID organizerId, String bearerToken, UUID eventId) {
        eventOwnershipClient.verifyOwnership(eventId, organizerId, bearerToken);

        Map<RsvpStatus, Long> rsvpCounts = new EnumMap<>(RsvpStatus.class);
        for (Object[] row : guestRepository.countGroupedByRsvpStatus(eventId)) {
            rsvpCounts.put((RsvpStatus) row[0], ((Number) row[1]).longValue());
        }

        Map<AttendanceStatus, Long> attendanceCounts = new EnumMap<>(AttendanceStatus.class);
        for (Object[] row : guestRepository.countGroupedByAttendanceStatus(eventId)) {
            attendanceCounts.put((AttendanceStatus) row[0], ((Number) row[1]).longValue());
        }

        long pending = rsvpCounts.getOrDefault(RsvpStatus.PENDING, 0L);
        long confirmed = rsvpCounts.getOrDefault(RsvpStatus.CONFIRMED, 0L);
        long declined = rsvpCounts.getOrDefault(RsvpStatus.DECLINED, 0L);

        return new GuestStatsResponse(
                eventId,
                pending + confirmed + declined,
                pending,
                confirmed,
                declined,
                attendanceCounts.getOrDefault(AttendanceStatus.NOT_CHECKED_IN, 0L),
                attendanceCounts.getOrDefault(AttendanceStatus.CHECKED_IN, 0L),
                attendanceCounts.getOrDefault(AttendanceStatus.NO_SHOW, 0L)
        );
    }

    @Transactional
    public CsvImportResponse importGuestsCsv(
            UUID organizerId,
            String bearerToken,
            UUID eventId,
            MultipartFile file
    ) {
        var settings = guestSettings.snapshot();
        if (!settings.csvImportEnabled()) {
            throw new CsvImportDisabledException();
        }
        if (file == null || file.isEmpty()) {
            throw new InvalidCsvException("CSV file must not be empty");
        }
        long maxFileBytes = settings.csvMaxFileSizeBytes();
        if (file.getSize() > maxFileBytes) {
            throw new InvalidCsvException("CSV file exceeds maximum size of " + maxFileBytes + " bytes");
        }

        // Verify ownership ONCE before parsing/writing rows
        eventOwnershipClient.verifyOwnership(eventId, organizerId, bearerToken);

        GuestCsvParser.ParsedCsvResult parsed;
        try {
            parsed = csvParser.parse(file.getInputStream(), settings.csvMaxRows());
        } catch (IOException ex) {
            throw new InvalidCsvException("Unable to read uploaded CSV file: " + ex.getMessage());
        }

        // Deduplicate within file preserving first occurrence
        Map<String, GuestCsvParser.ParsedGuestRow> uniqueInFile = new LinkedHashMap<>();
        int skippedDuplicates = 0;
        for (GuestCsvParser.ParsedGuestRow row : parsed.validRows()) {
            if (uniqueInFile.putIfAbsent(row.normalizedEmail(), row) != null) {
                skippedDuplicates++;
            }
        }

        List<GuestEntity> toInsert = new ArrayList<>();
        if (!uniqueInFile.isEmpty()) {
            Set<String> existingEmails = guestRepository.findNormalizedEmailsByEventIdAndNormalizedEmailIn(
                    eventId, uniqueInFile.keySet()
            );
            for (GuestCsvParser.ParsedGuestRow row : uniqueInFile.values()) {
                if (existingEmails.contains(row.normalizedEmail())) {
                    skippedDuplicates++;
                } else {
                    toInsert.add(new GuestEntity(
                            UUID.randomUUID(),
                            eventId,
                            row.email(),
                            row.fullName(),
                            row.notes()
                    ));
                }
            }
        }

        int maxGuests = settings.maxGuestsPerEvent();
        long currentCount = guestRepository.countByEventId(eventId);
        if (currentCount + toInsert.size() > maxGuests) {
            throw new GuestQuotaExceededException(maxGuests);
        }

        if (!toInsert.isEmpty()) {
            guestRepository.saveAll(toInsert);
        }

        log.info("CSV import completed for eventId={}: processed={}, imported={}, duplicates={}, invalid={}",
                eventId, parsed.totalRowsProcessed(), toInsert.size(), skippedDuplicates, parsed.errors().size());

        return new CsvImportResponse(
                parsed.totalRowsProcessed(),
                toInsert.size(),
                skippedDuplicates,
                parsed.errors().size(),
                parsed.errors()
        );
    }

    private GuestEntity requireGuestInEvent(UUID guestId, UUID eventId) {
        return guestRepository.findByIdAndEventId(guestId, eventId)
                .orElseThrow(() -> new GuestNotFoundException(guestId));
    }

    private String normalizeOptionalText(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
