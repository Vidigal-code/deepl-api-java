package com.java.vidigal.code.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.java.vidigal.code.exception.DeepLApiException;
import com.java.vidigal.code.exception.DeepLException;
import com.java.vidigal.code.request.TranslationRequest;
import com.java.vidigal.code.request.TranslationResponse;
import com.java.vidigal.code.utilities.cache.TranslationCache;
import com.java.vidigal.code.utilities.config.DeepLConfig;
import com.java.vidigal.code.utilities.ratelimit.TokenBucketRateLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A robust implementation of {@link DeepLClient} for interacting with the DeepL translation API.
 * <p>
 * This thread-safe class supports synchronous and asynchronous translations with features such as:
 * <ul>
 *     <li>Caching via {@link TranslationCache} for improved performance.</li>
 *     <li>Rate limiting with {@link TokenBucketRateLimiter} to respect API quotas.</li>
 *     <li>Retry logic for transient failures using the configured backoff strategy.</li>
 *     <li>Circuit breaker pattern to prevent cascading failures: it opens after consecutive
 *     transient failures (retryable HTTP statuses or network errors), not after rejected requests.</li>
 *     <li>Monitoring statistics for operational insights.</li>
 * </ul>
 * <p>
 * It uses {@link HttpClient} for HTTP communication, Jackson for JSON processing, and SLF4J for logging.
 * Implements {@link Closeable} for graceful resource cleanup.
 * </p>
 *
 * @author Vidigal
 */
public class DeepLClientImpl implements DeepLClient, Closeable {

    private static final Logger logger = LoggerFactory.getLogger(DeepLClientImpl.class);
    private static final Set<DeepLClientImpl> INSTANCES = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean SHUTDOWN_HOOK_REGISTERED = new AtomicBoolean(false);

    private static final int HTTP_OK = 200;
    private static final Set<Integer> RETRYABLE_STATUS_CODES = Set.of(429, 500, 502, 503, 504);
    private static final String AUTH_SCHEME = "DeepL-Auth-Key ";
    private static final String JSON_CONTENT_TYPE = "application/json";
    private static final String HTTP_ERROR_PREFIX = "HTTP_";
    private static final String CLIENT_CLOSED = "Client is closed";
    private static final int MAX_CACHE_ENTRIES = 1000;
    private static final int CIRCUIT_FAILURE_THRESHOLD = 5;
    private static final Duration CIRCUIT_RESET_TIMEOUT = Duration.ofSeconds(30);
    private static final long EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS = 60;
    private static final double NANOS_PER_MILLI = 1_000_000.0;

    private final HttpClient httpClient;
    private final boolean ownsHttpClient;
    private final ObjectMapper objectMapper;
    private final TokenBucketRateLimiter rateLimiter;
    private final ExecutorService virtualThreadExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final CircuitBreaker circuitBreaker = new CircuitBreaker(CIRCUIT_FAILURE_THRESHOLD, CIRCUIT_RESET_TIMEOUT);
    private final AtomicLong successCount = new AtomicLong();
    private final AtomicLong failureCount = new AtomicLong();
    private final AtomicLong totalLatencyNanos = new AtomicLong();
    private final Map<String, AtomicLong> errorTypeCounts = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicReference<DeepLConfig> config;
    private final AtomicReference<TranslationCache> cache;

    /**
     * Constructs a client with the specified configuration.
     * <p>
     * The client creates and owns its {@link HttpClient}, which is released by {@link #close()}.
     * </p>
     * <p>
     * <strong>Warning:</strong> If {@link DeepLConfig#isTrackInstances()} is enabled, instances are
     * tracked in a static collection, which may cause memory leaks in managed environments (e.g., Spring,
     * Jakarta EE) during application redeployment. Use with caution and prefer container-managed lifecycle
     * (e.g., {@code @PreDestroy}) in such environments.
     * </p>
     *
     * @param config the client configuration, must not be null
     * @throws IllegalArgumentException if config is null
     */
    public DeepLClientImpl(DeepLConfig config) {
        this(requireConfig(config), newHttpClient(config), new ObjectMapper(), true);
    }

    /**
     * Constructs a client with injected dependencies.
     * <p>
     * The caller keeps ownership of {@code httpClient}: it is not closed by {@link #close()}.
     * </p>
     * <p>
     * <strong>Warning:</strong> If {@link DeepLConfig#isTrackInstances()} is enabled, instances are
     * tracked in a static collection, which may cause memory leaks in managed environments (e.g., Spring,
     * Jakarta EE) during application redeployment. Use with caution and prefer container-managed lifecycle
     * (e.g., {@code @PreDestroy}) in such environments.
     * </p>
     *
     * @param config       the client configuration, must not be null
     * @param httpClient   the HTTP client for API communication
     * @param objectMapper the JSON mapper for serialization
     * @throws IllegalArgumentException if config is null
     */
    public DeepLClientImpl(DeepLConfig config, HttpClient httpClient, ObjectMapper objectMapper) {
        this(requireConfig(config), httpClient, objectMapper, false);
    }

    private DeepLClientImpl(DeepLConfig config, HttpClient httpClient, ObjectMapper objectMapper, boolean ownsHttpClient) {
        this.config = new AtomicReference<>(config);
        this.httpClient = httpClient;
        this.ownsHttpClient = ownsHttpClient;
        this.objectMapper = objectMapper;
        this.rateLimiter = new TokenBucketRateLimiter(
                config.getMaxRequestsPerSecond(),
                config.getRateLimitCooldown(),
                config.isCacheEnabled()
        );
        this.cache = new AtomicReference<>(config.isCacheEnabled() ? newCache(config) : null);
        if (config.isTrackInstances()) {
            INSTANCES.add(this);
            if (config.isClosedThreadAuto()) {
                registerShutdownHook();
            }
        }
    }

    private static DeepLConfig requireConfig(DeepLConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("Configuration cannot be null");
        }
        return config;
    }

    private static HttpClient newHttpClient(DeepLConfig config) {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_2)
                .connectTimeout(Duration.ofMillis(config.getConnectionTimeout()))
                .build();
    }

    private static TranslationCache newCache(DeepLConfig config) {
        return new TranslationCache(
                config.getCacheTtlMillis(),
                MAX_CACHE_ENTRIES,
                config.isPersistentCacheEnabled(),
                config.getPersistentCachePath(),
                config.getCleanupIntervalMillis(),
                Clock.systemUTC()
        );
    }

    /**
     * Reloads the client configuration dynamically.
     * <p>
     * Applies the new API URL, authentication key, socket timeout, retry and rate limiter settings
     * to subsequent requests. Creates a cache if caching was enabled, or clears and removes the
     * existing one (including its persistent file) if caching was disabled. An existing cache keeps
     * the settings it was created with, and the connection timeout is fixed at construction time.
     * </p>
     *
     * @param newConfig the new configuration, must not be null
     * @throws IllegalArgumentException if newConfig is null
     */
    public synchronized void reloadConfig(DeepLConfig newConfig) {
        config.set(requireConfig(newConfig));
        rateLimiter.update(newConfig.getMaxRequestsPerSecond(), newConfig.getRateLimitCooldown());
        TranslationCache current = cache.get();
        if (newConfig.isCacheEnabled() && current == null) {
            cache.set(newCache(newConfig));
        } else if (!newConfig.isCacheEnabled() && current != null) {
            cache.set(null);
            current.clear();
            current.close();
        }
    }

    @Override
    public TranslationResponse translate(TranslationRequest request) throws DeepLException {
        if (closed.get()) {
            throw new DeepLException(CLIENT_CLOSED);
        }
        TranslationCache activeCache = cache.get();
        TranslationResponse cached = activeCache == null ? null
                : activeCache.get(request.getTextSegments(), request.getTargetLang(), request.getSourceLang());
        if (cached != null) {
            return cached;
        }
        if (circuitBreaker.isOpen()) {
            throw new DeepLException("Service temporarily unavailable");
        }
        long startNanos = System.nanoTime();
        try {
            TranslationResponse response = requestTranslation(request, config.get());
            circuitBreaker.recordSuccess();
            successCount.incrementAndGet();
            if (activeCache != null) {
                activeCache.put(request.getTextSegments(), request.getTargetLang(), request.getSourceLang(), response);
            }
            return response;
        } catch (DeepLException e) {
            if (isRetryable(e)) {
                // Only failures that point at an unhealthy service count; a rejected request does not.
                circuitBreaker.recordFailure();
            }
            failureCount.incrementAndGet();
            throw e;
        } finally {
            totalLatencyNanos.addAndGet(System.nanoTime() - startNanos);
        }
    }

    /**
     * {@inheritDoc}
     * <p>
     * Runs {@link #translate(TranslationRequest)} on a virtual thread. A failed translation completes
     * the future exceptionally with the {@link DeepLException} as its cause.
     * </p>
     */
    @Override
    public CompletableFuture<TranslationResponse> translateAsync(TranslationRequest request) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return translate(request);
                } catch (DeepLException e) {
                    throw new CompletionException(e);
                }
            }, virtualThreadExecutor);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(new DeepLException(CLIENT_CLOSED, e));
        }
    }

    /**
     * Sends the request to the API, retrying transient failures, and parses the response.
     *
     * @param request the translation request
     * @param current the configuration snapshot used for the whole operation
     * @return the translation response
     * @throws DeepLException if the request cannot be serialized, all attempts fail, or the response is invalid
     */
    private TranslationResponse requestTranslation(TranslationRequest request, DeepLConfig current) throws DeepLException {
        String requestBody;
        try {
            requestBody = objectMapper.writeValueAsString(request);
        } catch (JsonProcessingException e) {
            throw failure(new DeepLException("Failed to serialize translation request", e));
        }
        String responseBody = sendWithRetry(requestBody, current);
        try {
            return objectMapper.readValue(responseBody, TranslationResponse.class);
        } catch (JsonProcessingException e) {
            throw failure(new DeepLException("Failed to parse DeepL API response", e));
        }
    }

    /**
     * Sends the request, retrying retryable HTTP statuses and I/O failures with the configured backoff.
     *
     * @param requestBody the serialized request
     * @param current     the configuration snapshot
     * @return the body of the successful response
     * @throws DeepLException if a non-retryable error occurs or all attempts fail
     */
    private String sendWithRetry(String requestBody, DeepLConfig current) throws DeepLException {
        int maxAttempts = current.isRetryEnabled() ? current.getMaxRetries() + 1 : 1;
        int attempt = 1;
        while (true) {
            try {
                return send(requestBody, current);
            } catch (DeepLException e) {
                if (attempt >= maxAttempts || !isRetryable(e)) {
                    throw e;
                }
                long backoffMillis = current.getRetryStrategy().getNextDelay(attempt);
                logger.warn("Attempt {}/{} failed ({}), retrying in {}ms", attempt, maxAttempts, e.getMessage(), backoffMillis);
                pause(backoffMillis);
                attempt++;
            }
        }
    }

    /**
     * Performs a single HTTP exchange, honouring the rate limit.
     *
     * @return the response body of a successful (HTTP 200) exchange
     * @throws DeepLApiException if the API answers with a non-200 status
     * @throws DeepLException    if the exchange fails with an I/O error or is interrupted
     */
    private String send(String requestBody, DeepLConfig current) throws DeepLException {
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(current.getApiUrl()))
                .header("Authorization", AUTH_SCHEME + current.getAuthKey())
                .header("Content-Type", JSON_CONTENT_TYPE)
                .timeout(Duration.ofMillis(current.getSocketTimeout()))
                .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                .build();
        try {
            rateLimiter.acquire();
            HttpResponse<String> response = httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != HTTP_OK) {
                incrementErrorCount(HTTP_ERROR_PREFIX + response.statusCode());
                throw new DeepLApiException("DeepL API request failed with status: " + response.statusCode(), response.statusCode());
            }
            return response.body();
        } catch (IOException e) {
            throw failure(new DeepLException("Failed to send translation request", e));
        } catch (InterruptedException e) {
            throw interrupted(e);
        }
    }

    private static boolean isRetryable(DeepLException e) {
        if (e instanceof DeepLApiException apiException) {
            return RETRYABLE_STATUS_CODES.contains(apiException.getStatusCode());
        }
        return e.getCause() instanceof IOException;
    }

    private void pause(long millis) throws DeepLException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw interrupted(e);
        }
    }

    private DeepLException interrupted(InterruptedException e) {
        Thread.currentThread().interrupt();
        return failure(new DeepLException("Translation interrupted", e));
    }

    /**
     * Records the error type of a failure caused by an underlying exception and returns it for throwing.
     */
    private DeepLException failure(DeepLException e) {
        incrementErrorCount(e.getCause().getClass().getSimpleName());
        return e;
    }

    /**
     * Returns the translation cache, if enabled.
     *
     * @return the {@link TranslationCache}, or null if caching is disabled
     */
    public TranslationCache getCache() {
        return cache.get();
    }

    /**
     * Retrieves monitoring statistics for the client.
     * <p>
     * Requests answered from the cache or rejected by the circuit breaker never reach the API and
     * are not counted as successes or failures. The average latency covers each counted request
     * end to end, including rate limiting, retries and backoff.
     * </p>
     *
     * @return a {@link MonitoringStats} object with cache, rate limiter, and request statistics
     */
    public MonitoringStats getMonitoringStats() {
        TranslationCache activeCache = cache.get();
        CacheMonitoringStats cacheStats = activeCache != null ? new CacheMonitoringStats(
                activeCache.getCacheHits(),
                activeCache.getCacheMisses(),
                activeCache.getCacheSize(),
                activeCache.getCacheHitRatio(),
                activeCache.getAllCache()
        ) : null;

        long successes = successCount.get();
        long failures = failureCount.get();
        long totalRequests = successes + failures;
        double avgLatencyMillis = totalRequests == 0 ? 0 : totalLatencyNanos.get() / (totalRequests * NANOS_PER_MILLI);

        Map<String, Long> errorCountsSnapshot = new HashMap<>();
        errorTypeCounts.forEach((key, value) -> errorCountsSnapshot.put(key, value.get()));

        return new MonitoringStats(
                cacheStats,
                rateLimiter.getStats(),
                successes,
                failures,
                avgLatencyMillis,
                Map.copyOf(errorCountsSnapshot)
        );
    }

    /**
     * Releases all resources held by the client. Equivalent to {@link #shutdown()}.
     */
    @Override
    public void close() {
        shutdown();
    }

    /**
     * Shuts down the client: waits up to 60 seconds for pending asynchronous translations, then
     * stops the cache cleanup thread and the HTTP client created by this instance.
     * <p>
     * Calling this method more than once has no effect.
     * </p>
     */
    public void shutdown() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        INSTANCES.remove(this);
        virtualThreadExecutor.shutdown();
        try {
            if (!virtualThreadExecutor.awaitTermination(EXECUTOR_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                virtualThreadExecutor.shutdownNow();
                logger.warn("Executor did not terminate gracefully");
            }
        } catch (InterruptedException e) {
            virtualThreadExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        TranslationCache activeCache = cache.get();
        if (activeCache != null) {
            activeCache.close();
        }
        if (ownsHttpClient) {
            httpClient.shutdownNow();
        }
    }

    /**
     * Registers a JVM shutdown hook for automatic cleanup.
     */
    private static void registerShutdownHook() {
        if (SHUTDOWN_HOOK_REGISTERED.compareAndSet(false, true)) {
            Runtime.getRuntime().addShutdownHook(new Thread(
                    () -> List.copyOf(INSTANCES).forEach(DeepLClientImpl::shutdown),
                    "DeepLClientImpl-Shutdown-Hook"));
        }
    }

    /**
     * Increments the count for a specific error type.
     *
     * @param errorType the error type (e.g., HTTP status or exception name)
     */
    private void incrementErrorCount(String errorType) {
        errorTypeCounts.computeIfAbsent(errorType, k -> new AtomicLong()).incrementAndGet();
    }

    /**
     * Record for client monitoring statistics.
     *
     * @param cacheStats           cache performance metrics, or null if caching is disabled
     * @param rateLimiterStats     rate limiter statistics
     * @param successCount         number of translations successfully fetched from the API
     * @param failureCount         number of translations that failed
     * @param averageLatencyMillis average latency of the counted translations in milliseconds
     * @param errorTypeCounts      unmodifiable map of error types (HTTP status or exception name) to their counts
     */
    public record MonitoringStats(
            CacheMonitoringStats cacheStats,
            TokenBucketRateLimiter.RateLimiterStats rateLimiterStats,
            long successCount,
            long failureCount,
            double averageLatencyMillis,
            Map<String, Long> errorTypeCounts
    ) {
    }

    /**
     * Record for cache performance metrics.
     *
     * @param cacheHits     number of cache hits
     * @param cacheMisses   number of cache misses
     * @param cacheSize     current number of cache entries
     * @param cacheHitRatio ratio of hits to total requests
     * @param cacheEntries  list of all cache entries
     */
    public record CacheMonitoringStats(
            long cacheHits,
            long cacheMisses,
            int cacheSize,
            double cacheHitRatio,
            List<TranslationCache.CacheEntry> cacheEntries
    ) {
    }
}
