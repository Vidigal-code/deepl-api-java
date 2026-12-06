package com.java.vidigal.code.example;

import com.java.vidigal.code.DeepLPlugin;
import com.java.vidigal.code.client.DeepLClientImpl;
import com.java.vidigal.code.exception.DeepLException;
import com.java.vidigal.code.utilities.config.DeepLConfig;
import com.java.vidigal.code.utilities.ratelimit.TokenBucketRateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

/**
 * Example class demonstrating the usage of {@link DeepLPlugin} for synchronous and asynchronous translations
 * with the DeepL API, including configuration, cache monitoring, and resource management.
 * <p>
 * The API endpoint and authentication key are read from the {@code DEEPL_API_URL} and
 * {@code DEEPL_AUTH_KEY} environment variables (or the {@code deepl.api.url} and
 * {@code deepl.auth.key} system properties), so no credential is ever kept in source code.
 * </p>
 */
public class DeepLPluginExample {

    private static final Logger logger = LoggerFactory.getLogger(DeepLPluginExample.class);
    private static final String DEFAULT_API_URL = "https://api-free.deepl.com/v2/translate";

    /**
     * Main method to demonstrate the functionality of {@link DeepLPlugin}.
     * Shows how to:
     * <ul>
     *     <li>Create plugins with basic and advanced configurations</li>
     *     <li>Perform synchronous, batch and asynchronous translations</li>
     *     <li>Monitor cache and rate limiter statistics</li>
     *     <li>Release resources with try-with-resources</li>
     * </ul>
     *
     * @param args Command-line arguments (not used).
     * @throws DeepLException       If a translation fails.
     * @throws ExecutionException   If the asynchronous translation fails.
     * @throws InterruptedException If the thread is interrupted while waiting for the asynchronous translation.
     */
    public static void main(String[] args) throws DeepLException, ExecutionException, InterruptedException {
        String apiUrl = System.getenv().getOrDefault("DEEPL_API_URL", DEFAULT_API_URL);
        String authKey = System.getenv("DEEPL_AUTH_KEY");
        if (authKey == null || authKey.isBlank()) {
            logger.error("Set the DEEPL_AUTH_KEY environment variable to run this example");
            return;
        }

        // Basic configuration: API URL and auth key only
        try (DeepLPlugin plugin = new DeepLPlugin(apiUrl, authKey)) {
            List<String> batch = plugin.translateBatch(List.of("Hello World", "hi"), "es", "en");
            logger.info("Batch translation: {}", batch);

            // Source language is auto-detected
            logger.info("Single translation: {}", plugin.translateText("Hello, world!", "ES"));
        }

        // Advanced configuration using the DeepLConfig builder
        DeepLConfig config = DeepLConfig.builder()
                .apiUrl(apiUrl)
                .authKey(authKey)
                .connectionTimeout(5000)    // 5 seconds to connect
                .socketTimeout(10000)       // 10 seconds per request
                .maxRequestsPerSecond(10)   // Limit to 10 requests per second
                .maxRetries(3)              // Retry transient failures up to 3 times
                .rateLimitCooldown(5000)    // 5-second cooldown once the rate limit is hit
                .enableRetry(true)
                .enableCache(true)
                .build();

        try (DeepLPlugin plugin = new DeepLPlugin(config)) {
            logger.info("Translation: {}", plugin.translateText("Hello", "FR"));

            // Served from the cache, then transformed asynchronously
            CompletableFuture<String> upperCased = plugin.translateTextAsync("Hello", "FR")
                    .thenApply(String::toUpperCase);
            logger.info("Async translation: {}", upperCased.get());

            DeepLClientImpl.MonitoringStats stats = plugin.getMonitoringStats();
            DeepLClientImpl.CacheMonitoringStats cacheStats = stats.cacheStats();
            logger.info("Cache: hits={}, misses={}, size={}",
                    cacheStats.cacheHits(), cacheStats.cacheMisses(), cacheStats.cacheSize());

            TokenBucketRateLimiter.RateLimiterStats rateLimiterStats = stats.rateLimiterStats();
            logger.info("Rate limiter: tokens={}, capacity={}, refills={}",
                    rateLimiterStats.currentTokens(), rateLimiterStats.capacity(), rateLimiterStats.refillCount());

            plugin.clearCache();
        }
    }
}
