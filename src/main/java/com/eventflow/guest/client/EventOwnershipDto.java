package com.eventflow.guest.client;

import java.time.OffsetDateTime;
import java.util.UUID;

public record EventOwnershipDto(
        UUID eventId,
        UUID organizerId,
        String name,
        String location,
        OffsetDateTime eventDateTime,
        String status,
        boolean ownedByCaller
) {
}
