package com.java.vidigal.code.test.client;

import com.java.vidigal.code.client.CircuitBreaker;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the {@link CircuitBreaker} state machine.
 */
class CircuitBreakerTest {

    private static final int THRESHOLD = 3;
    private static final Duration NEVER_RESETS = Duration.ofHours(1);
    private static final Duration RESETS_IMMEDIATELY = Duration.ZERO;

    private static void fail(CircuitBreaker breaker, int times) {
        for (int i = 0; i < times; i++) {
            breaker.recordFailure();
        }
    }

    @Test
    void shouldStayClosedBelowThreshold() {
        CircuitBreaker breaker = new CircuitBreaker(THRESHOLD, NEVER_RESETS);

        fail(breaker, THRESHOLD - 1);

        assertFalse(breaker.isOpen());
    }

    @Test
    void shouldOpenWhenThresholdIsReached() {
        CircuitBreaker breaker = new CircuitBreaker(THRESHOLD, NEVER_RESETS);

        fail(breaker, THRESHOLD);

        assertTrue(breaker.isOpen());
    }

    @Test
    void shouldCountOnlyConsecutiveFailures() {
        CircuitBreaker breaker = new CircuitBreaker(THRESHOLD, NEVER_RESETS);

        fail(breaker, THRESHOLD - 1);
        breaker.recordSuccess();
        fail(breaker, THRESHOLD - 1);

        assertFalse(breaker.isOpen(), "A success must reset the failure count");
    }

    @Test
    void shouldCloseAfterSuccessfulProbe() {
        CircuitBreaker breaker = new CircuitBreaker(THRESHOLD, RESETS_IMMEDIATELY);
        fail(breaker, THRESHOLD);

        assertFalse(breaker.isOpen(), "Reset timeout elapsed: probing is allowed");
        breaker.recordSuccess();
        fail(breaker, THRESHOLD - 1);

        assertFalse(breaker.isOpen(), "A closed circuit needs a full threshold of failures to reopen");
    }

    @Test
    void shouldReopenAfterFailedProbe() {
        Duration resetTimeout = Duration.ofSeconds(30);
        AtomicLong nowNanos = new AtomicLong();
        CircuitBreaker breaker = new CircuitBreaker(THRESHOLD, resetTimeout, nowNanos::get);
        fail(breaker, THRESHOLD);
        assertTrue(breaker.isOpen());

        nowNanos.addAndGet(resetTimeout.toNanos());
        assertFalse(breaker.isOpen(), "Reset timeout elapsed: probing is allowed");
        breaker.recordFailure();

        assertTrue(breaker.isOpen(), "A single failed probe reopens the circuit");
        nowNanos.addAndGet(resetTimeout.toNanos() - 1);
        assertTrue(breaker.isOpen(), "The reset timeout restarts when the circuit reopens");
    }

    @Test
    void shouldRejectInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(0, NEVER_RESETS));
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(THRESHOLD, null));
        Duration negative = Duration.ofMillis(-1);
        assertThrows(IllegalArgumentException.class, () -> new CircuitBreaker(THRESHOLD, negative));
        assertThrows(NullPointerException.class, () -> new CircuitBreaker(THRESHOLD, NEVER_RESETS, null));
    }
}
