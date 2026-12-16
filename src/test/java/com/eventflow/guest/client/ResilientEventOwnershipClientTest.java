package com.eventflow.guest.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.eventflow.guest.config.EventServiceClientProperties;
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
import org.springframework.beans.factory.ObjectProvider;

/**
 * Verifies timeouts, retry with backoff, circuit breaker state transitions,
 * and fail-closed behavior against a real local HTTP server stub.
 */
class ResilientEventOwnershipClientTest {

    private HttpServer server;
    private AtomicInteger requestCount;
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
        EventServiceClientProperties props = new EventServiceClientProperties(
                baseUrl,
                500,
                readTimeoutMs,
                new EventServiceClientProperties.ResilienceProperties(
                        4, cbMinCalls, 50, 5000, 50, 10000, 2,
                        retryMaxAttempts, 20, 1.5, 0.2,
                        10, 0
                )
        );
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ObjectProvider<io.micrometer.core.instrument.MeterRegistry> provider = new ObjectProvider<>() {
            @Override
            public io.micrometer.core.instrument.MeterRegistry getIfAvailable() {
                return registry;
            }
        };
        return new ResilientEventOwnershipClient(props, provider);
    }

    @Test
    void retriesTransient503AndSucceeds() {
        failFirstN = 2;
        responseCode = 200;
        ResilientEventOwnershipClient client = buildClient(1000, 4, 3);

        EventOwnershipDto dto = client.verifyOwnership(eventId, organizerId, "bearer-token");

        assertThat(dto.ownedByCaller()).isTrue();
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
