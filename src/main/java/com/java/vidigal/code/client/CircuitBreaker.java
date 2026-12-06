package com.java.vidigal.code.client;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * A thread-safe circuit breaker to prevent cascading failures in distributed systems.
 * <p>
 * The circuit breaker operates in three states: {@link State#CLOSED}, {@link State#OPEN}, and
 * {@link State#HALF_OPEN}. In {@code CLOSED}, requests are allowed. After reaching the failure
 * threshold, it transitions to {@code OPEN}, rejecting requests. After a reset timeout, it moves
 * to {@code HALF_OPEN}, letting requests through to probe the service. A successful probe resets to
 * {@code CLOSED}, while a failed one reopens the circuit. Only consecutive failures count: any
 * success resets the failure count.
 * </p>
 *
 * @author Vidigal
 */
public class CircuitBreaker {

    private static final Logger logger = LoggerFactory.getLogger(CircuitBreaker.class);
    private final int failureThreshold;
    private final long resetTimeoutNanos;
    private final LongSupplier nanoTime;
    private int consecutiveFailures;
    private State state = State.CLOSED;
    private long openedAtNanos;

    /**
     * Creates a circuit breaker with the specified failure threshold and reset timeout.
     *
     * @param threshold the number of consecutive failures to trigger {@code OPEN} state, must be positive
     * @param timeout   the duration to wait in {@code OPEN} before transitioning to {@code HALF_OPEN}, must be non-negative
     * @throws IllegalArgumentException if threshold is not positive or timeout is null/negative
     */
    public CircuitBreaker(int threshold, Duration timeout) {
        this(threshold, timeout, System::nanoTime);
    }

    /**
     * Creates a circuit breaker that measures the reset timeout with a custom monotonic time source.
     *
     * @param threshold the number of consecutive failures to trigger {@code OPEN} state, must be positive
     * @param timeout   the duration to wait in {@code OPEN} before transitioning to {@code HALF_OPEN}, must be non-negative
     * @param nanoTime  a monotonic time source in nanoseconds, such as {@link System#nanoTime()}
     * @throws IllegalArgumentException if threshold is not positive or timeout is null/negative
     * @throws NullPointerException     if nanoTime is null
     */
    public CircuitBreaker(int threshold, Duration timeout, LongSupplier nanoTime) {
        if (threshold <= 0) {
            throw new IllegalArgumentException("Failure threshold must be positive");
        }
        if (timeout == null || timeout.isNegative()) {
            throw new IllegalArgumentException("Reset timeout must not be null or negative");
        }
        this.failureThreshold = threshold;
        this.resetTimeoutNanos = timeout.toNanos();
        this.nanoTime = Objects.requireNonNull(nanoTime, "Time source must not be null");
    }

    /**
     * Checks if the circuit breaker is in the {@code OPEN} state.
     * <p>
     * If in {@code OPEN} and the reset timeout has elapsed, transitions to {@code HALF_OPEN}.
     * </p>
     *
     * @return true if the circuit breaker is {@code OPEN}, false otherwise
     */
    public synchronized boolean isOpen() {
        if (state == State.OPEN && nanoTime.getAsLong() - openedAtNanos >= resetTimeoutNanos) {
            state = State.HALF_OPEN;
            logger.info("Circuit breaker transitioned to HALF_OPEN after timeout");
        }
        return state == State.OPEN;
    }

    /**
     * Records a successful request.
     * <p>
     * Resets the consecutive failure count and, if in {@code HALF_OPEN}, transitions to {@code CLOSED}.
     * </p>
     */
    public synchronized void recordSuccess() {
        consecutiveFailures = 0;
        if (state == State.HALF_OPEN) {
            state = State.CLOSED;
            logger.info("Circuit breaker transitioned to CLOSED after successful request");
        }
    }

    /**
     * Records a failed request.
     * <p>
     * A failure while {@code HALF_OPEN} reopens the circuit immediately. While {@code CLOSED}, the
     * circuit opens once the number of consecutive failures reaches the threshold.
     * </p>
     */
    public synchronized void recordFailure() {
        consecutiveFailures++;
        boolean probeFailed = state == State.HALF_OPEN;
        boolean thresholdReached = state == State.CLOSED && consecutiveFailures >= failureThreshold;
        if (probeFailed || thresholdReached) {
            state = State.OPEN;
            openedAtNanos = nanoTime.getAsLong();
            logger.warn("Circuit breaker opened after {} consecutive failures", consecutiveFailures);
        }
    }

    /**
     * Enum representing the circuit breaker states.
     */
    public enum State {
        /**
         * Allows all requests to pass through.
         */
        CLOSED,
        /**
         * Rejects all requests.
         */
        OPEN,
        /**
         * Lets requests through to probe system health.
         */
        HALF_OPEN
    }
}
