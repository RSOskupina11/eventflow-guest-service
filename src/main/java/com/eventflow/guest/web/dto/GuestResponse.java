package com.eventflow.guest.web.dto;

import com.eventflow.guest.domain.AttendanceStatus;
import com.eventflow.guest.domain.RsvpStatus;
import java.time.OffsetDateTime;
import java.util.UUID;

public record GuestResponse(
        UUID id,
        UUID eventId,
        String email,
        String fullName,
        RsvpStatus rsvpStatus,
        AttendanceStatus attendanceStatus,
        OffsetDateTime rsvpRespondedAt,
        OffsetDateTime checkedInAt,
        String notes,
        Long version,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
