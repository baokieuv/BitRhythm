package com.bit_rhythm.gateway.config;

import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;

import java.time.Duration;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class ResilienceConfigTest {

    @SuppressWarnings("unchecked")
    private Resilience4JConfigBuilder.Resilience4JCircuitBreakerConfiguration configurationFor(String id) {
        Resilience4JCircuitBreakerFactory factory = mock(Resilience4JCircuitBreakerFactory.class);
        new ResilienceConfig().defaultCircuitBreaker().customize(factory);

        ArgumentCaptor<Function<String, Resilience4JConfigBuilder.Resilience4JCircuitBreakerConfiguration>> captor =
                ArgumentCaptor.forClass(Function.class);
        verify(factory).configureDefault(captor.capture());
        return captor.getValue().apply(id);
    }

    @Test
    void defaultCircuitBreakerUsesCountBasedWindowOf20() {
        CircuitBreakerConfig config = configurationFor("auth-service").getCircuitBreakerConfig();

        assertEquals(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED, config.getSlidingWindowType());
        assertEquals(20, config.getSlidingWindowSize());
        assertEquals(10, config.getMinimumNumberOfCalls());
        assertEquals(50f, config.getFailureRateThreshold());
        assertEquals(3, config.getPermittedNumberOfCallsInHalfOpenState());
    }

    @Test
    void circuitStaysOpenFor20Seconds() {
        CircuitBreakerConfig config = configurationFor("x").getCircuitBreakerConfig();
        assertEquals(Duration.ofSeconds(20).toMillis(), config.getWaitIntervalFunctionInOpenState().apply(1));
    }

    @Test
    void timeLimiterIsFarAboveTheHttpClientReadTimeout() {
        // application.yaml read-timeout is 15s; the limiter must never fire first (its library default is 1s).
        Duration limiter = configurationFor("x").getTimeLimiterConfig().getTimeoutDuration();

        assertEquals(Duration.ofSeconds(60), limiter);
        assertTrue(limiter.compareTo(Duration.ofSeconds(15)) > 0);
    }

    @Test
    void sameDefaultAppliesToEveryRouteId() {
        assertEquals(configurationFor("a").getCircuitBreakerConfig().getSlidingWindowSize(),
                configurationFor("zzz").getCircuitBreakerConfig().getSlidingWindowSize());
    }
}
