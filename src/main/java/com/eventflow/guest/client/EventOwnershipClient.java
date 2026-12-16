package com.eventflow.guest.client;

import java.util.UUID;

public interface EventOwnershipClient {

    /**
     * Verifies via Event Service that the authenticated caller owns the target event.
     * Fails closed with EventServiceUnavailableException if Event Service cannot be reached.
     */
    EventOwnershipDto verifyOwnership(UUID eventId, UUID expectedOrganizerId, String bearerToken);
}
