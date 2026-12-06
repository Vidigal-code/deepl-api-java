package com.java.vidigal.code.test.config;

import com.java.vidigal.code.utilities.config.ExponentialBackoffStrategy;
import com.java.vidigal.code.utilities.config.RetryStrategy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tests for {@link ExponentialBackoffStrategy}.
 */
class ExponentialBackoffStrategyTest {

    @ParameterizedTest(name = "attempt {0} waits {1} ms")
    @CsvSource({"1, 100", "2, 200", "3, 400", "4, 800", "5, 1000", "30, 1000"})
    void shouldGrowExponentiallyUpToTheMaximum(int attempt, long expectedDelayMillis) {
        RetryStrategy strategy = new ExponentialBackoffStrategy(100, 2.0, 1000);

        assertEquals(expectedDelayMillis, strategy.getNextDelay(attempt));
    }

    @Test
    void shouldRejectNonPositiveAttempt() {
        RetryStrategy strategy = new ExponentialBackoffStrategy(100, 2.0, 1000);

        assertThrows(IllegalArgumentException.class, () -> strategy.getNextDelay(0));
    }

    @ParameterizedTest(name = "base={0}, multiplier={1}, max={2}")
    @CsvSource({"0, 2.0, 1000", "100, 1.0, 1000", "100, 2.0, 0", "100, 2.0, 50"})
    void shouldRejectInvalidSettings(long baseDelayMillis, double multiplier, long maxDelayMillis) {
        assertThrows(IllegalArgumentException.class,
                () -> new ExponentialBackoffStrategy(baseDelayMillis, multiplier, maxDelayMillis));
    }
}
