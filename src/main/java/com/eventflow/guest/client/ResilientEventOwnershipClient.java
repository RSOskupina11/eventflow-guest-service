package com.eventflow.guest.client;

import com.eventflow.guest.config.EventServiceClientProperties;
import com.eventflow.guest.web.error.EventAccessDeniedException;
import com.eventflow.guest.web.error.EventNotFoundException;
import com.eventflow.guest.web.error.EventServiceUnavailableException;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedRetryMetrics;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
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
    private static final String INSTANCE_NAME = "eventService";

    private final RestClient restClient;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final Bulkhead bulkhead;

    public ResilientEventOwnershipClient(
            EventServiceClientProperties properties,
            ObjectProvider<MeterRegistry> meterRegistryProvider
    ) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(properties.connectTimeoutMs()));
        requestFactory.setReadTimeout(Duration.ofMillis(properties.readTimeoutMs()));

        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();

        EventServiceClientProperties.ResilienceProperties r = properties.resilience();

        CircuitBreakerConfig cbConfig = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(r.circuitBreakerSlidingWindowSize())
                .minimumNumberOfCalls(r.circuitBreakerMinimumCalls())
                .failureRateThreshold(r.circuitBreakerFailureRateThreshold())
                .slowCallDurationThreshold(Duration.ofMillis(r.circuitBreakerSlowCallDurationMs()))
                .slowCallRateThreshold(r.circuitBreakerSlowCallRateThreshold())
                .waitDurationInOpenState(Duration.ofMillis(r.circuitBreakerWaitDurationOpenMs()))
                .permittedNumberOfCallsInHalfOpenState(r.circuitBreakerPermittedHalfOpenCalls())
                .ignoreExceptions(EventNotFoundException.class, EventAccessDeniedException.class)
                .build();
        CircuitBreakerRegistry cbRegistry = CircuitBreakerRegistry.of(cbConfig);
        this.circuitBreaker = cbRegistry.circuitBreaker(INSTANCE_NAME);

        RetryConfig retryConfig = RetryConfig.custom()
                .maxAttempts(r.retryMaxAttempts())
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
                        r.retryInitialIntervalMs(),
                        r.retryMultiplier(),
                        r.retryRandomizationFactor()
                ))
                .retryExceptions(EventServiceUnavailableException.class, ResourceAccessException.class)
                .ignoreExceptions(
                        EventNotFoundException.class,
                        EventAccessDeniedException.class,
                        CallNotPermittedException.class,
                        BulkheadFullException.class
                )
                .build();
        RetryRegistry retryRegistry = RetryRegistry.of(retryConfig);
        this.retry = retryRegistry.retry(INSTANCE_NAME);

        BulkheadConfig bulkheadConfig = BulkheadConfig.custom()
                .maxConcurrentCalls(r.bulkheadMaxConcurrentCalls())
                .maxWaitDuration(Duration.ofMillis(r.bulkheadMaxWaitMs()))
                .build();
        BulkheadRegistry bulkheadRegistry = BulkheadRegistry.of(bulkheadConfig);
        this.bulkhead = bulkheadRegistry.bulkhead(INSTANCE_NAME);

        MeterRegistry meterRegistry = meterRegistryProvider.getIfAvailable();
        if (meterRegistry != null) {
            TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(cbRegistry).bindTo(meterRegistry);
            TaggedRetryMetrics.ofRetryRegistry(retryRegistry).bindTo(meterRegistry);
            TaggedBulkheadMetrics.ofBulkheadRegistry(bulkheadRegistry).bindTo(meterRegistry);
        }
    }

    @Override
    public EventOwnershipDto verifyOwnership(UUID eventId, UUID expectedOrganizerId, String bearerToken) {
        Supplier<EventOwnershipDto> supplier = () -> executeOwnershipCall(eventId, expectedOrganizerId, bearerToken);
        supplier = Bulkhead.decorateSupplier(bulkhead, supplier);
        supplier = CircuitBreaker.decorateSupplier(circuitBreaker, supplier);
        supplier = Retry.decorateSupplier(retry, supplier);

        try {
            return supplier.get();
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
        return circuitBreaker.getState();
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
