package com.eventflow.guest.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.event-service")
public record EventServiceClientProperties(
        @NotBlank String baseUrl,
        @Min(100) @Max(10000) int connectTimeoutMs,
        @Min(100) @Max(30000) int readTimeoutMs,
        @Valid ResilienceProperties resilience
) {
    public EventServiceClientProperties {
        if (resilience == null) {
            resilience = new ResilienceProperties(20, 10, 50, 1500, 50, 30000, 5, 3, 200, 2.0, 0.5, 25, 0);
        }
    }

    public record ResilienceProperties(
            @Min(2) int circuitBreakerSlidingWindowSize,
            @Min(1) int circuitBreakerMinimumCalls,
            @Min(1) @Max(100) float circuitBreakerFailureRateThreshold,
            @Min(100) long circuitBreakerSlowCallDurationMs,
            @Min(1) @Max(100) float circuitBreakerSlowCallRateThreshold,
            @Min(500) long circuitBreakerWaitDurationOpenMs,
            @Min(1) int circuitBreakerPermittedHalfOpenCalls,
            @Min(1) @Max(5) int retryMaxAttempts,
            @Min(10) long retryInitialIntervalMs,
            @DecimalMin("1.0") double retryMultiplier,
            @DecimalMin("0.0") @DecimalMax("1.0") double retryRandomizationFactor,
            @Min(1) int bulkheadMaxConcurrentCalls,
            @Min(0) long bulkheadMaxWaitMs
    ) {
    }
}
