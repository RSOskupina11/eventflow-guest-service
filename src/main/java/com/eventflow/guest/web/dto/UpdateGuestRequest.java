package com.eventflow.guest.web.dto;

import com.eventflow.guest.domain.AttendanceStatus;
import com.eventflow.guest.domain.RsvpStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;

@Schema(description = "Request payload to partially update guest details, RSVP status, or attendance status")
public record UpdateGuestRequest(
        @Schema(example = "ana.novak@example.com")
        @Email(message = "Guest email must be a valid email address")
        @Size(max = 320, message = "Email must be at most 320 characters")
        String email,

        @Schema(example = "Ana Novak")
        @Size(max = 200, message = "Full name must be at most 200 characters")
        String fullName,

        @Schema(example = "CONFIRMED")
        RsvpStatus rsvpStatus,

        @Schema(example = "CHECKED_IN")
        AttendanceStatus attendanceStatus,

        @Schema(example = "Arrived at 09:50")
        @Size(max = 500, message = "Notes must be at most 500 characters")
        String notes
) {
}
