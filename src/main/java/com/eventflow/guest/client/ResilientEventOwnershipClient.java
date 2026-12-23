package com.eventflow.guest.client;

import com.eventflow.resilience.ResilienceClientFactory;
import com.eventflow.resilience.ResilientExecutor;
import com.eventflow.guest.config.GuestSettings;
import com.eventflow.guest.web.error.EventAccessDeniedException;
import com.eventflow.guest.web.error.EventNotFoundException;
import com.eventflow.guest.web.error.EventServiceUnavailableException;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Resilient HTTP client for Event Service ownership checks.
 * Enforces explicit connect/read timeouts, Bulkhead concurrency limits,
 * Circuit Breaker (ignoring 403/404 business outcomes), and Retry with
 * exponential backoff + jitter (transient errors only).
 * Fails closed on Event Service unavailability to preserve authorization guarantees.
 */
@Component
public class ResilientEventOwnershipClient implements EventOwnershipClient {

    private static final Logger log = LoggerFactory.getLogger(ResilientEventOwnershipClient.class);
    private static final ResilienceClientFactory.Policy OWNERSHIP = new ResilienceClientFactory.Policy(
            error -> error instanceof EventServiceUnavailableException || error instanceof ResourceAccessException,
            error -> error instanceof EventNotFoundException || error instanceof EventAccessDeniedException);

    private final RestClient restClient;
    private final ResilientExecutor executor;

    public ResilientEventOwnershipClient(GuestSettings settings, ResilienceClientFactory factory) {
        // Keep the existing Micrometer instance label for dashboards.
        executor = factory.client("event-service", "eventService", OWNERSHIP);
        restClient = executor.httpClient().baseUrl(settings.getEventServiceBaseUrl()).build();
    }

    @Override
    public EventOwnershipDto verifyOwnership(UUID eventId, UUID expectedOrganizerId, String bearerToken) {
        try {
            return executor.executeWithRetry(() -> executeOwnershipCall(eventId, expectedOrganizerId, bearerToken));
        } catch (CallNotPermittedException ex) {
            log.warn("Event Service circuit breaker OPEN while verifying eventId={}", eventId);
            throw new EventServiceUnavailableException(
                    "Event Service is temporarily unavailable (circuit open)", ex);
        } catch (BulkheadFullException ex) {
            log.warn("Event Service bulkhead saturated while verifying eventId={}", eventId);
            throw new EventServiceUnavailableException(
                    "Event Service concurrency limit reached; please retry shortly", ex);
        }
    }

    CircuitBreaker.State circuitBreakerState() {
        return executor.circuitBreakerState();
    }

    private EventOwnershipDto executeOwnershipCall(UUID eventId, UUID expectedOrganizerId, String bearerToken) {
        try {
            EventOwnershipDto response = restClient.get()
                    .uri("/internal/events/{eventId}/ownership", eventId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken)
                    .retrieve()
                    .body(EventOwnershipDto.class);

            if (response == null || !response.ownedByCaller()
                    || !expectedOrganizerId.equals(response.organizerId())) {
                throw new EventNotFoundException(eventId);
            }
            return response;
        } catch (HttpClientErrorException ex) {
            HttpStatusCode status = ex.getStatusCode();
            if (status.value() == 404) {
                throw new EventNotFoundException(eventId);
            }
            if (status.value() == 403 || status.value() == 401) {
                throw new EventAccessDeniedException("Caller is not authorized to access event " + eventId);
            }
            throw new EventServiceUnavailableException(
                    "Unexpected client error from Event Service: HTTP " + status.value(), ex);
        } catch (HttpServerErrorException ex) {
            log.warn("Event Service returned HTTP {} for eventId={}", ex.getStatusCode().value(), eventId);
            throw new EventServiceUnavailableException(
                    "Event Service returned HTTP " + ex.getStatusCode().value(), ex);
        } catch (ResourceAccessException ex) {
            log.warn("Event Service unreachable/timed out for eventId={}: {}", eventId, ex.getMessage());
            throw new EventServiceUnavailableException(
                    "Unable to reach Event Service to verify event ownership", ex);
        }
    }
}
