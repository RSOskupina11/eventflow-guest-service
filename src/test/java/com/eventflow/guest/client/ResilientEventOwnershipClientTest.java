package com.eventflow.guest.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eventflow.etcd.config.ConfigurationProvider;
import com.eventflow.resilience.ResilienceClientFactory;
import com.eventflow.resilience.ResilienceProperties;
import com.eventflow.guest.web.error.EventAccessDeniedException;
import com.eventflow.guest.config.GuestSettings;
import com.eventflow.guest.web.error.EventNotFoundException;
import com.eventflow.guest.web.error.EventServiceUnavailableException;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import com.eventflow.guest.config.TestSettings;

/**
 * Verifies timeouts, retry with backoff, circuit breaker state transitions,
 * and fail-closed behavior against a real local HTTP server stub.
 */
class ResilientEventOwnershipClientTest {

    private HttpServer server;
    private AtomicInteger requestCount;
    private volatile String authorization;
    private volatile int responseCode = 200;
    private volatile int failFirstN = 0;
    private volatile long responseDelayMs = 0;
    private final UUID organizerId = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();

    @BeforeEach
    void startStubServer() throws IOException {
        requestCount = new AtomicInteger(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/internal/events/", exchange -> {
            authorization = exchange.getRequestHeaders().getFirst("Authorization");
            int attempt = requestCount.incrementAndGet();
            if (responseDelayMs > 0) {
                try {
                    Thread.sleep(responseDelayMs);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            int code = attempt <= failFirstN ? 503 : responseCode;
            byte[] body = code == 200
                    ? ("{\"eventId\":\"" + eventId + "\",\"organizerId\":\"" + organizerId
                    + "\",\"name\":\"Demo\",\"location\":\"FRI\",\"status\":\"ACTIVE\",\"ownedByCaller\":true}")
                    .getBytes(StandardCharsets.UTF_8)
                    : "{}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void stopStubServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private ResilientEventOwnershipClient buildClient(int readTimeoutMs, int cbMinCalls, int retryMaxAttempts) {
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        String prefix = "eventflow.resilience.clients.event-service.";
        var environment = TestSettings.environment()
                .withProperty("app.event-service.base-url", baseUrl)
                .withProperty(prefix + "connect-timeout-ms", "500")
                .withProperty(prefix + "read-timeout-ms", Integer.toString(readTimeoutMs))
                .withProperty(prefix + "circuit-breaker-sliding-window-size", "4")
                .withProperty(prefix + "circuit-breaker-minimum-calls", Integer.toString(cbMinCalls))
                .withProperty(prefix + "circuit-breaker-failure-rate-threshold", "50")
                .withProperty(prefix + "circuit-breaker-slow-call-duration-ms", "5000")
                .withProperty(prefix + "circuit-breaker-slow-call-rate-threshold", "50")
                .withProperty(prefix + "circuit-breaker-wait-duration-open-ms", "10000")
                .withProperty(prefix + "circuit-breaker-permitted-half-open-calls", "2")
                .withProperty(prefix + "retry-max-attempts", Integer.toString(retryMaxAttempts))
                .withProperty(prefix + "retry-initial-interval-ms", "20")
                .withProperty(prefix + "retry-multiplier", "1.5")
                .withProperty(prefix + "retry-randomization-factor", "0.2")
                .withProperty(prefix + "bulkhead-max-concurrent-calls", "10")
                .withProperty(prefix + "bulkhead-max-wait-ms", "0");
        var properties = Binder.get(environment).bind("eventflow.resilience", ResilienceProperties.class).get();
        var factory = new ResilienceClientFactory(properties, new SimpleMeterRegistry());
        var settings = new GuestSettings(new ConfigurationProvider(environment, GuestSettings.dynamicSchema()));
        return new ResilientEventOwnershipClient(settings, factory);
    }

    @Test
    void timeoutAliasesInApplicationYamlRespectSharedDefaultsAndNamedOverrides() {
        var environment = TestSettings.environment()
                .withProperty("eventflow.resilience.defaults.read-timeout-ms", "2500");
        var defaults = Binder.get(environment).bindOrCreate("eventflow.resilience", ResilienceProperties.class);
        assertThat(defaults.forClient("event-service").connectTimeoutMs()).isEqualTo(1000);
        assertThat(defaults.forClient("event-service").readTimeoutMs()).isEqualTo(2500);

        environment.setProperty("EVENT_SERVICE_CONNECT_TIMEOUT_MS", "700");
        environment.setProperty("EVENT_SERVICE_READ_TIMEOUT_MS", "900");
        var legacy = Binder.get(environment).bindOrCreate("eventflow.resilience", ResilienceProperties.class);
        assertThat(legacy.forClient("event-service").connectTimeoutMs()).isEqualTo(700);
        assertThat(legacy.forClient("event-service").readTimeoutMs()).isEqualTo(900);

        environment.setProperty("eventflow.resilience.clients.event-service.read-timeout-ms", "1200");
        var named = Binder.get(environment).bindOrCreate("eventflow.resilience", ResilienceProperties.class);
        assertThat(named.forClient("event-service").readTimeoutMs()).isEqualTo(1200);
    }

    @Test
    void authorizationFailuresAreNotRetriedOrCountedByTheBreaker() {
        var client = buildClient(1000, 2, 3);
        for (int status : new int[]{401, 403, 403}) {
            responseCode = status;
            assertThatThrownBy(() -> client.verifyOwnership(eventId, organizerId, "bearer-token"))
                    .isInstanceOf(EventAccessDeniedException.class);
        }
        assertThat(requestCount.get()).isEqualTo(3);
        assertThat(client.circuitBreakerState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void retriesTransient503AndSucceeds() {
        failFirstN = 2;
        responseCode = 200;
        ResilientEventOwnershipClient client = buildClient(1000, 4, 3);

        EventOwnershipDto dto = client.verifyOwnership(eventId, organizerId, "bearer-token");

        assertThat(dto.ownedByCaller()).isTrue();
        assertThat(authorization).isEqualTo("Bearer bearer-token");
        assertThat(requestCount.get()).isEqualTo(3);
        assertThat(client.circuitBreakerState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void doesNotRetryOrTripCircuitBreakerOn404BusinessOutcome() {
        responseCode = 404;
        ResilientEventOwnershipClient client = buildClient(1000, 2, 3);

        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> client.verifyOwnership(eventId, organizerId, "bearer-token"))
                    .isInstanceOf(EventNotFoundException.class);
        }

        assertThat(requestCount.get()).isEqualTo(4);
        assertThat(client.circuitBreakerState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void opensCircuitBreakerOnPersistent503AndFailsClosedWithoutCallingServer() {
        responseCode = 503;
        ResilientEventOwnershipClient client = buildClient(1000, 2, 2);

        // First call executes 2 retry attempts -> 2 failures >= minimumCalls(2) -> breaker OPENS
        assertThatThrownBy(() -> client.verifyOwnership(eventId, organizerId, "bearer-token"))
                .isInstanceOf(EventServiceUnavailableException.class);
        assertThat(client.circuitBreakerState()).isEqualTo(CircuitBreaker.State.OPEN);
        int callsBeforeOpen = requestCount.get();

        // Subsequent call fails fast without touching downstream server
        assertThatThrownBy(() -> client.verifyOwnership(eventId, organizerId, "bearer-token"))
                .isInstanceOf(EventServiceUnavailableException.class)
                .hasMessageContaining("circuit open");
        assertThat(requestCount.get()).isEqualTo(callsBeforeOpen);
    }

    @Test
    void enforcesExplicitReadTimeoutAndFailsClosed() {
        responseDelayMs = 400;
        responseCode = 200;
        ResilientEventOwnershipClient client = buildClient(150, 4, 1);

        assertThatThrownBy(() -> client.verifyOwnership(eventId, organizerId, "bearer-token"))
                .isInstanceOf(EventServiceUnavailableException.class);
    }
}
