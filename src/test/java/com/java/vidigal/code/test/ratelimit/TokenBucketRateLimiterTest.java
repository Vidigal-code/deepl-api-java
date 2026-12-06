package com.java.vidigal.code.test.ratelimit;

import com.java.vidigal.code.utilities.ratelimit.TokenBucketRateLimiter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the {@link TokenBucketRateLimiter} class, verifying its functionality in enforcing
 * rate limits using a token bucket algorithm. Tests cover token acquisition within capacity, token
 * refill over time, blocking behavior when tokens are depleted, handling of concurrent access, and
 * validation of constructor parameters.
 */
class TokenBucketRateLimiterTest {

    /**
     * Instance of {@link TokenBucketRateLimiter} under test, initialized with a capacity of 5 tokens
     * and a refill period of 1000 milliseconds.
     */
    private TokenBucketRateLimiter rateLimiter;

    /**
     * Sets up the test environment before each test. Initializes a new
     * {@link TokenBucketRateLimiter} with a capacity of 5 tokens, a refill period of 1000 milliseconds,
     * and logging disabled.
     */
    @BeforeEach
    void setUp() {
        rateLimiter = new TokenBucketRateLimiter(5, 1000, false);
    }

    /**
     * Tests that {@link TokenBucketRateLimiter#acquire} allows acquiring tokens within the configured
     * capacity. Verifies that after acquiring all available tokens, the current token count is zero
     * and the capacity remains as configured.
     *
     * @throws InterruptedException if the thread is interrupted during token acquisition.
     */
    @Test
    void shouldAcquireTokensWithinCapacity() throws InterruptedException {
        for (int i = 0; i < 5; i++) {
            rateLimiter.acquire();
        }
        TokenBucketRateLimiter.RateLimiterStats stats = rateLimiter.getStats();
        assertEquals(0, stats.currentTokens(), "Current tokens should be 0 after acquiring all");
        assertEquals(5, stats.capacity(), "Capacity should remain 5");
    }

    /**
     * Tests that an emptied bucket is refilled over time, so a further token can be acquired.
     *
     * @throws InterruptedException if the thread is interrupted while acquiring tokens.
     */
    @Test
    void shouldRefillTokensAfterTime() throws InterruptedException {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(100, 0, false);
        for (int i = 0; i < 100; i++) {
            limiter.acquire();
        }

        limiter.acquire(); // blocks until the bucket is refilled

        assertTrue(limiter.getStats().refillCount() > 0, "A refill should have happened to grant the extra token");
    }

    /**
     * Tests that {@link TokenBucketRateLimiter#acquire} blocks when tokens are depleted until new
     * tokens are refilled. Verifies that multiple threads attempting to acquire tokens wait for the
     * refill period, and the total execution time reflects the cooldown period.
     *
     * @throws InterruptedException if the thread is interrupted while awaiting the latch.
     */
    @Test
    void shouldBlockWhenTokensDepleted() throws InterruptedException {
        ExecutorService executor = Executors.newFixedThreadPool(6);
        CountDownLatch latch = new CountDownLatch(6);

        long startTime = System.currentTimeMillis();
        for (int i = 0; i < 6; i++) {
            executor.submit(() -> {
                try {
                    rateLimiter.acquire();
                    latch.countDown();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        assertTrue(latch.await(2, TimeUnit.SECONDS), "All threads should complete within 2 seconds");
        long elapsed = System.currentTimeMillis() - startTime;
        assertTrue(elapsed >= 1000, "Elapsed time should reflect cooldown period");
        executor.shutdown();
    }

    /**
     * Tests that constructing a {@link TokenBucketRateLimiter} with an invalid (zero or negative)
     * capacity throws an {@link IllegalArgumentException} with the appropriate error message.
     */
    @Test
    void shouldThrowExceptionForInvalidCapacity() {
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> new TokenBucketRateLimiter(0, 1000, false),
                "Expected IllegalArgumentException for invalid capacity"
        );
        assertEquals("Max requests per second must be positive", exception.getMessage(),
                "Exception message should indicate positive capacity required");
    }

    /**
     * Tests that {@link TokenBucketRateLimiter} handles concurrent access correctly. Verifies that
     * multiple threads acquiring tokens respect the rate limit, and the current token count remains
     * within the configured capacity.
     *
     * @throws InterruptedException if the thread is interrupted while awaiting the latch.
     */
    @Test
    void shouldHandleConcurrentAccess() throws InterruptedException {
        ExecutorService executor = Executors.newFixedThreadPool(10);
        CountDownLatch latch = new CountDownLatch(10);

        for (int i = 0; i < 10; i++) {
            executor.submit(() -> {
                try {
                    rateLimiter.acquire();
                    latch.countDown();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        assertTrue(latch.await(3, TimeUnit.SECONDS), "All threads should complete within 3 seconds");
        TokenBucketRateLimiter.RateLimiterStats stats = rateLimiter.getStats();
        assertTrue(stats.currentTokens() <= 5, "Current tokens should not exceed capacity");
        executor.shutdown();
    }

    /**
     * Tests that a zero cooldown still waits for the next refill instead of spinning or failing.
     *
     * @throws InterruptedException if the thread is interrupted while acquiring tokens.
     */
    @Test
    void shouldWaitForRefillWhenCooldownIsZero() throws InterruptedException {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(20, 0, true);
        long start = System.nanoTime();

        for (int i = 0; i < 22; i++) {
            limiter.acquire();
        }

        long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(elapsedMillis >= 50, "Two tokens beyond the burst need two 50 ms refills, took " + elapsedMillis + " ms");
        assertTrue(elapsedMillis < 2000, "Waiting should be bounded by the refill interval, took " + elapsedMillis + " ms");
    }

    /**
     * Tests that {@link TokenBucketRateLimiter#tryAcquire()} never blocks and reports depletion.
     */
    @Test
    void shouldTryAcquireWithoutBlocking() {
        TokenBucketRateLimiter limiter = new TokenBucketRateLimiter(1, 1000, false);

        assertTrue(limiter.tryAcquire(), "The first token should be available");
        assertFalse(limiter.tryAcquire(), "The bucket should be empty right after");
    }

    /**
     * Tests that updating the limiter changes its capacity and trims the available tokens.
     */
    @Test
    void shouldApplyUpdatedLimits() {
        rateLimiter.update(2, 0);

        TokenBucketRateLimiter.RateLimiterStats stats = rateLimiter.getStats();
        assertEquals(2, stats.capacity(), "Capacity should follow the update");
        assertTrue(stats.currentTokens() <= 2, "Available tokens should not exceed the new capacity");
    }

    /**
     * Tests that invalid limits are rejected on construction and on update.
     */
    @Test
    void shouldRejectInvalidLimits() {
        assertThrows(IllegalArgumentException.class, () -> new TokenBucketRateLimiter(5, -1, false));
        assertThrows(IllegalArgumentException.class, () -> rateLimiter.update(0, 1000));
        assertThrows(IllegalArgumentException.class, () -> rateLimiter.update(5, -1));
    }
}
