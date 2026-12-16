package com.eventflow.guest.web.dto;

import java.util.UUID;

public record GuestStatsResponse(
        UUID eventId,
        long totalGuests,
        long pendingRsvp,
        long confirmedRsvp,
        long declinedRsvp,
        long notCheckedIn,
        long checkedIn,
        long noShow
) {
}
