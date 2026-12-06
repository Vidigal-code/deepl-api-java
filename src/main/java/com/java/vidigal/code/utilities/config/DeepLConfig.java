package com.java.vidigal.code.utilities.config;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Configuration class for the DeepL API client, encapsulating settings for API access, rate limiting,
 * retries, caching, and thread management.
 * <p>
 * This immutable class is constructed using the {@link DeepLConfigBuilder} and includes validation
 * to ensure required fields (e.g., API URL, auth key) are properly set. It supports features like
 * persistent caching, automatic thread shutdown, and configurable timeouts. It is designed for use
 * in the {@link com.java.vidigal.code.client.DeepLClientImpl}.
 * </p>
 *
 * @see DeepLConfigBuilder
 * @see com.java.vidigal.code.client.DeepLClientImpl
 * @since 1.0
 */
public class DeepLConfig {

    /**
     * The DeepL API endpoint URL (e.g., "https://api.deepl.com/v2/translate").
     */
    private final String apiUrl;

    /**
     * The authentication key for accessing the DeepL API.
     */
    private final String authKey;

    /**
     * The connection timeout for HTTP requests, in milliseconds.
     */
    private final int connectionTimeout;

    /**
     * The socket timeout for HTTP requests, in milliseconds.
     */
    private final int socketTimeout;

    /**
     * The maximum number of requests per second allowed by the rate limiter.
     */
    private final int maxRequestsPerSecond;

    /**
     * The maximum number of retry attempts for failed requests.
     */
    private final int maxRetries;

    /**
     * The cooldown period for rate limiting, in milliseconds.
     */
    private final long rateLimitCooldown;

    /**
     * Flag indicating whether retry logic is enabled for transient failures.
     */
    private final boolean retryEnabled;

    /**
     * Strategy for calculating retry delay intervals.
     */
    private final RetryStrategy retryStrategy;

    /**
     * Flag indicating whether caching of translation responses is enabled.
     */
    private final boolean cacheEnabled;

    /**
     * Flag indicating whether persistent cache storage to disk is enabled.
     */
    private final boolean persistentCacheEnabled;

    /**
     * File path for persistent cache storage, or null if not enabled.
     */
    private final String persistentCachePath;

    /**
     * Flag indicating whether threads should be automatically closed on JVM shutdown.
     */
    private final boolean closedThreadAuto;

    /**
     * Time-to-live for cache entries, in milliseconds; 0 disables TTL.
     */
    private final long cacheTtlMillis;

    /**
     * Interval for cache cleanup, in milliseconds; required if caching is enabled.
     */
    private final long cleanupIntervalMillis;

    /**
     * Flag indicating whether client instances should be tracked for automatic shutdown.
     */
    private final boolean trackInstances;

    /**
     * Constructs a new {@code DeepLConfig} using the provided builder.
     * <p>
     * Initializes all configuration fields and performs validation to ensure required fields are
     * properly set. Validation errors result in an {@link IllegalArgumentException}.
     * </p>
     * <p>
     * Example:
     * <pre>{@code
     * DeepLConfig config = DeepLConfig.builder()
     *     .apiUrl("https://api.deepl.com/v2/translate")
     *     .authKey("your-auth-key")
     *     .enableCache(true)
     *     .build();
     * }</pre>
     * </p>
     *
     * @param builder The builder containing configuration values.
     * @throws IllegalArgumentException if validation fails (e.g., null or empty auth key, invalid timeouts).
     * @since 1.0
     */
    DeepLConfig(DeepLConfigBuilder builder) {
        this.apiUrl = builder.getApiUrl();
        this.authKey = builder.getAuthKey();
        this.connectionTimeout = builder.getConnectionTimeout();
        this.socketTimeout = builder.getSocketTimeout();
        this.maxRequestsPerSecond = builder.getMaxRequestsPerSecond();
        this.maxRetries = builder.getMaxRetries();
        this.rateLimitCooldown = builder.getRateLimitCooldown();
        this.retryEnabled = builder.isRetryEnabled();
        this.cacheEnabled = builder.isCacheEnabled();
        this.persistentCacheEnabled = builder.isPersistentCacheEnabled();
        this.persistentCachePath = builder.getPersistentCachePath();
        this.closedThreadAuto = builder.isClosedThreadAuto();
        this.cacheTtlMillis = builder.getCacheTtlMillis();
        this.cleanupIntervalMillis = builder.getCleanupIntervalMillis();
        this.retryStrategy = builder.getRetryStrategy();
        this.trackInstances = builder.isTrackInstances();
        validate();
    }

    /**
     * Creates a new builder for constructing a {@code DeepLConfig} instance.
     * <p>
     * Example:
     * <pre>{@code
     * DeepLConfig config = DeepLConfig.builder()
     *     .apiUrl("https://api.deepl.com/v2/translate")
     *     .authKey("your-auth-key")
     *     .build();
     * }</pre>
     * </p>
     *
     * @return A new {@link DeepLConfigBuilder} instance.
     * @see DeepLConfigBuilder
     * @since 1.0
     */
    public static DeepLConfigBuilder builder() {
        return new DeepLConfigBuilder();
    }

    /**
     * Creates a {@link DeepLConfig} instance from system properties or environment variables.
     * <p>
     * Loads configuration values with the following precedence:
     * <ol>
     *     <li>System properties (e.g., {@code -Ddeepl.api.url=https://api.deepl.com})</li>
     *     <li>Environment variables (e.g., {@code DEEPL_API_URL=https://api.deepl.com})</li>
     *     <li>Default values from a new {@link DeepLConfigBuilder}</li>
     * </ol>
     * </p>
     * <p>
     * Supported configuration keys:
     * <ul>
     *     <li>{@code deepl.api.url}: API endpoint URL</li>
     *     <li>{@code deepl.auth.key}: Authentication key</li>
     *     <li>{@code deepl.connection.timeout}: Connection timeout in milliseconds</li>
     *     <li>{@code deepl.socket.timeout}: Socket timeout in milliseconds</li>
     *     <li>{@code deepl.max.requests.per.second}: Maximum requests per second</li>
     *     <li>{@code deepl.max.retries}: Maximum retry attempts</li>
     *     <li>{@code deepl.rate.limit.cooldown}: Rate limit cooldown in milliseconds</li>
     *     <li>{@code deepl.retry.enabled}: Enable retry logic (true/false)</li>
     *     <li>{@code deepl.cache.enabled}: Enable caching (true/false)</li>
     *     <li>{@code deepl.persistent.cache.enabled}: Enable persistent caching (true/false)</li>
     *     <li>{@code deepl.persistent.cache.path}: Persistent cache file path</li>
     *     <li>{@code deepl.closed.thread.auto}: Enable auto thread closure (true/false)</li>
     *     <li>{@code deepl.cache.ttl.millis}: Cache TTL in milliseconds</li>
     *     <li>{@code deepl.cleanup.interval.millis}: Cache cleanup interval in milliseconds</li>
     *     <li>{@code deepl.track.instances}: Track client instances (true/false)</li>
     * </ul>
     * </p>
     * <p>
     * Example:
     * <pre>{@code
     * // Set system properties
     * System.setProperty("deepl.api.url", "https://api.deepl.com/v2/translate");
     * System.setProperty("deepl.auth.key", "your-auth-key");
     * DeepLConfig config = DeepLConfig.fromProperties();
     * }</pre>
     * </p>
     *
     * @return A configured {@link DeepLConfig} instance.
     * @throws IllegalArgumentException if required properties are missing or invalid.
     * @see DeepLConfigBuilder
     * @since 1.0
     */
    public static DeepLConfig fromProperties() {
        DeepLConfigBuilder builder = DeepLConfig.builder();

        applyString("deepl.api.url", builder::apiUrl);
        applyString("deepl.auth.key", builder::authKey);
        applyNumber("deepl.connection.timeout", Integer::parseInt, builder::connectionTimeout);
        applyNumber("deepl.socket.timeout", Integer::parseInt, builder::socketTimeout);
        applyNumber("deepl.max.requests.per.second", Integer::parseInt, builder::maxRequestsPerSecond);
        applyNumber("deepl.max.retries", Integer::parseInt, builder::maxRetries);
        applyNumber("deepl.rate.limit.cooldown", Long::parseLong, builder::rateLimitCooldown);
        applyNumber("deepl.cache.ttl.millis", Long::parseLong, builder::cacheTtlMillis);
        applyNumber("deepl.cleanup.interval.millis", Long::parseLong, builder::cleanupIntervalMillis);
        applyBoolean("deepl.retry.enabled", builder::enableRetry);
        applyBoolean("deepl.cache.enabled", builder::enableCache);
        applyBoolean("deepl.closed.thread.auto", builder::closedThreadAuto);
        applyBoolean("deepl.track.instances", builder::trackInstances);
        applyBoolean("deepl.persistent.cache.enabled", enabled ->
                builder.enablePersistentCache(enabled, resolve("deepl.persistent.cache.path")));

        return builder.build();
    }

    /**
     * Resolves a configuration value from a system property or, failing that, from the matching
     * environment variable (dots replaced by underscores, upper-cased).
     *
     * @param key the property key (e.g., {@code deepl.api.url})
     * @return the configured value, or {@code null} if neither source defines it
     */
    private static String resolve(String key) {
        String property = System.getProperty(key);
        return property != null ? property : System.getenv(key.replace('.', '_').toUpperCase(Locale.ROOT));
    }

    private static void applyString(String key, Consumer<String> setter) {
        String value = resolve(key);
        if (value != null) {
            setter.accept(value);
        }
    }

    private static void applyBoolean(String key, Consumer<Boolean> setter) {
        applyString(key, value -> setter.accept(Boolean.parseBoolean(value)));
    }

    private static <N extends Number> void applyNumber(String key, Function<String, N> parser, Consumer<N> setter) {
        applyString(key, value -> {
            N number;
            try {
                number = parser.apply(value.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Configuration value for '" + key + "' must be a whole number", e);
            }
            setter.accept(number);
        });
    }

    /**
     * Validates the configuration fields.
     * <p>
     * Ensures that required fields (e.g., auth key, API URL) are non-null and non-empty, and that
     * numerical values (e.g., max requests, timeouts) are valid. Throws an
     * {@link IllegalArgumentException} if validation fails.
     * </p>
     *
     * @throws IllegalArgumentException if any validation check fails.
     * @since 1.0
     */
    private void validate() {
        if (retryEnabled && retryStrategy == null) {
            throw new IllegalArgumentException("Retry strategy must be specified when retries are enabled");
        }
        if (authKey == null || authKey.isBlank()) {
            throw new IllegalArgumentException("DeepL auth key cannot be null or empty");
        }
        if (apiUrl == null || apiUrl.isBlank()) {
            throw new IllegalArgumentException("DeepL API URL cannot be null or empty");
        }
        if (maxRequestsPerSecond <= 0) {
            throw new IllegalArgumentException("Max requests per second must be positive");
        }
        if (cacheTtlMillis < 0) {
            throw new IllegalArgumentException("Cache TTL must be non-negative");
        }
        if (persistentCacheEnabled && (persistentCachePath == null || persistentCachePath.isBlank())) {
            throw new IllegalArgumentException("Persistent cache path cannot be null or empty");
        }
        if (cacheEnabled && cleanupIntervalMillis <= 0) {
            throw new IllegalArgumentException("Cleanup interval must be positive");
        }
    }

    /**
     * Checks if client instances should be tracked for automatic shutdown.
     *
     * @return {@code true} if instance tracking is enabled; {@code false} otherwise.
     * @since 1.0
     */
    public boolean isTrackInstances() {
        return trackInstances;
    }

    /**
     * Returns the DeepL API endpoint URL.
     *
     * @return The API endpoint URL (e.g., "https://api.deepl.com/v2/translate").
     * @since 1.0
     */
    public String getApiUrl() {
        return apiUrl;
    }

    /**
     * Returns the authentication key for accessing the DeepL API.
     *
     * @return The authentication key.
     * @since 1.0
     */
    public String getAuthKey() {
        return authKey;
    }

    /**
     * Returns the connection timeout for HTTP requests.
     *
     * @return The connection timeout in milliseconds.
     * @since 1.0
     */
    public int getConnectionTimeout() {
        return connectionTimeout;
    }

    /**
     * Returns the socket timeout for HTTP requests.
     *
     * @return The socket timeout in milliseconds.
     * @since 1.0
     */
    public int getSocketTimeout() {
        return socketTimeout;
    }

    /**
     * Returns the maximum number of requests per second allowed by the rate limiter.
     *
     * @return The maximum requests per second.
     * @since 1.0
     */
    public int getMaxRequestsPerSecond() {
        return maxRequestsPerSecond;
    }

    /**
     * Returns the maximum number of retry attempts for failed requests.
     *
     * @return The maximum retry attempts.
     * @since 1.0
     */
    public int getMaxRetries() {
        return maxRetries;
    }

    /**
     * Returns the cooldown period for rate limiting.
     *
     * @return The rate limit cooldown in milliseconds.
     * @since 1.0
     */
    public long getRateLimitCooldown() {
        return rateLimitCooldown;
    }

    /**
     * Checks if retry logic is enabled for transient failures.
     *
     * @return {@code true} if retry logic is enabled; {@code false} otherwise.
     * @since 1.0
     */
    public boolean isRetryEnabled() {
        return retryEnabled;
    }

    /**
     * Returns the retry strategy used when retry is enabled.
     *
     * @return The {@link RetryStrategy} for retry delays.
     * @see ExponentialBackoffStrategy
     * @since 1.0
     */
    public RetryStrategy getRetryStrategy() {
        return retryStrategy;
    }

    /**
     * Checks if response caching is enabled.
     *
     * @return {@code true} if caching is enabled; {@code false} otherwise.
     * @since 1.0
     */
    public boolean isCacheEnabled() {
        return cacheEnabled;
    }

    /**
     * Checks if persistent disk caching is enabled.
     *
     * @return {@code true} if persistent caching is enabled; {@code false} otherwise.
     * @since 1.0
     */
    public boolean isPersistentCacheEnabled() {
        return persistentCacheEnabled;
    }

    /**
     * Returns the file path for persistent cache storage.
     *
     * @return The persistent cache file path, or {@code null} if not specified.
     * @since 1.0
     */
    public String getPersistentCachePath() {
        return persistentCachePath;
    }

    /**
     * Checks if threads should be automatically closed on JVM shutdown.
     *
     * @return {@code true} if automatic thread closure is enabled; {@code false} otherwise.
     * @since 1.0
     */
    public boolean isClosedThreadAuto() {
        return closedThreadAuto;
    }

    /**
     * Returns the time-to-live for cache entries.
     *
     * @return The cache TTL in milliseconds; 0 disables TTL.
     * @since 1.0
     */
    public long getCacheTtlMillis() {
        return cacheTtlMillis;
    }

    /**
     * Returns the interval for performing cache cleanup.
     *
     * @return The cache cleanup interval in milliseconds.
     * @since 1.0
     */
    public long getCleanupIntervalMillis() {
        return cleanupIntervalMillis;
    }
}
