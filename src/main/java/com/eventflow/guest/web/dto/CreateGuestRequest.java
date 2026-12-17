package com.eventflow.guest.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Request payload to manually add a guest to an event")
public record CreateGuestRequest(
        @Schema(example = "ana.novak@example.com")
        @NotBlank(message = "Guest email must not be blank")
        @Email(message = "Guest email must be a valid email address")
        @Size(max = 320, message = "Email must be at most 320 characters")
        String email,

        @Schema(example = "Ana Novak")
        @Size(max = 200, message = "Full name must be at most 200 characters")
        String fullName,

        @Schema(example = "Vegetarian meal preference")
        @Size(max = 500, message = "Notes must be at most 500 characters")
        String notes
) {
}
