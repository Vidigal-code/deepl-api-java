package com.java.vidigal.code.utilities.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.java.vidigal.code.request.TranslationResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A thread-safe cache for storing {@link TranslationResponse} objects.
 * <p>
 * Supports time-to-live (TTL) expiration, least-recently-used (LRU) eviction with O(1) complexity,
 * and optional persistent storage to disk using JSON. Uses a synchronized {@link LinkedHashMap}
 * with access-order enabled for efficient LRU eviction and thread safety, with periodic cleanup
 * of expired entries on a daemon thread.
 * </p>
 * <p>
 * Entries are keyed by a SHA-256 digest of the text segments plus the language pair, so distinct
 * requests never share an entry and the original texts are not kept as keys.
 * </p>
 * <p>
 * Call {@link #close()} when the cache is no longer needed to stop the cleanup thread.
 * </p>
 *
 * @author Vidigal
 */
public class TranslationCache implements AutoCloseable {

    private static final Logger logger = LoggerFactory.getLogger(TranslationCache.class);
    private static final long LOG_FREQUENCY = 100;
    private static final long MIN_CLEANUP_INTERVAL_MILLIS = 1000;
    private static final long SCHEDULER_SHUTDOWN_TIMEOUT_SECONDS = 5;
    private static final String KEY_DIGEST_ALGORITHM = "SHA-256";
    private static final String CLEANUP_THREAD_NAME = "deepl-cache-cleanup";
    private static final String TEMPORARY_SUFFIX = ".tmp";
    private static final TypeReference<Map<String, CacheEntry>> PERSISTED_CACHE_TYPE = new TypeReference<>() {
    };

    private final Map<String, CacheEntry> cache;
    private final AtomicLong cacheHits = new AtomicLong(0);
    private final AtomicLong cacheMisses = new AtomicLong(0);
    private final AtomicLong accessCount = new AtomicLong(0);
    private final long ttlMillis;
    private final int maxCacheSize;
    private final ScheduledExecutorService cleanupScheduler;
    private final Path persistentCachePath;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Clock clock;

    /**
     * Constructs a cache with the specified parameters.
     *
     * @param ttlMillis              time-to-live in milliseconds; 0 disables TTL
     * @param maxCacheSize           maximum number of entries, must be positive
     * @param persistentCacheEnabled whether to enable disk persistence
     * @param persistentCachePath    file path for persistence, required if enabled
     * @throws IllegalArgumentException if parameters are invalid
     */
    public TranslationCache(long ttlMillis, int maxCacheSize, boolean persistentCacheEnabled, String persistentCachePath) {
        this(ttlMillis, maxCacheSize, persistentCacheEnabled, persistentCachePath, Clock.systemUTC());
    }

    /**
     * Constructs a cache with a custom clock for testing.
     * <p>
     * Expired entries are cleaned up every half TTL, but never more often than once per second.
     * </p>
     *
     * @param ttlMillis              time-to-live in milliseconds; 0 disables TTL
     * @param maxCacheSize           maximum number of entries, must be positive
     * @param persistentCacheEnabled whether to enable disk persistence
     * @param persistentCachePath    file path for persistence, required if enabled
     * @param clock                  clock for timestamp calculations
     * @throws IllegalArgumentException if parameters or clock are invalid
     */
    public TranslationCache(long ttlMillis, int maxCacheSize, boolean persistentCacheEnabled, String persistentCachePath, Clock clock) {
        this(ttlMillis, maxCacheSize, persistentCacheEnabled, persistentCachePath,
                Math.max(ttlMillis / 2, MIN_CLEANUP_INTERVAL_MILLIS), clock);
    }

    /**
     * Constructs a cache with an explicit cleanup interval.
     *
     * @param ttlMillis              time-to-live in milliseconds; 0 disables TTL
     * @param maxCacheSize           maximum number of entries, must be positive
     * @param persistentCacheEnabled whether to enable disk persistence
     * @param persistentCachePath    file path for persistence, required if enabled
     * @param cleanupIntervalMillis  interval between removals of expired entries, must be positive
     * @param clock                  clock for timestamp calculations
     * @throws IllegalArgumentException if parameters are invalid
     * @throws NullPointerException     if clock is null
     */
    public TranslationCache(long ttlMillis, int maxCacheSize, boolean persistentCacheEnabled, String persistentCachePath,
                            long cleanupIntervalMillis, Clock clock) {
        if (ttlMillis < 0) {
            throw new IllegalArgumentException("TTL must be non-negative");
        }
        if (maxCacheSize <= 0) {
            throw new IllegalArgumentException("Maximum cache size must be positive");
        }
        if (persistentCacheEnabled && (persistentCachePath == null || persistentCachePath.isBlank())) {
            throw new IllegalArgumentException("Persistent cache path must not be null or blank when persistence is enabled");
        }
        if (cleanupIntervalMillis <= 0) {
            throw new IllegalArgumentException("Cleanup interval must be positive");
        }
        this.ttlMillis = ttlMillis;
        this.maxCacheSize = maxCacheSize;
        this.persistentCachePath = persistentCacheEnabled ? Path.of(persistentCachePath) : null;
        this.clock = Objects.requireNonNull(clock, "Clock must not be null");
        this.cache = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                return size() > maxCacheSize;
            }
        });
        loadCacheFromDisk();
        this.cleanupScheduler = ttlMillis > 0 ? startCleanupScheduler(cleanupIntervalMillis) : null;
    }

    /**
     * Retrieves a translation response for a single text from the cache.
     *
     * @param text       the input text
     * @param targetLang the target language code
     * @param sourceLang the source language code, or null
     * @return the cached response, or null if not found or expired
     */
    public TranslationResponse get(String text, String targetLang, String sourceLang) {
        return get(text, targetLang, sourceLang, false);
    }

    /**
     * Retrieves a translation response for a single text, optionally ignoring TTL.
     *
     * @param text       the input text
     * @param targetLang the target language code
     * @param sourceLang the source language code, or null
     * @param ignoreTtl  whether to bypass TTL checks
     * @return the cached response, or null if not found or expired (unless ignoreTtl is true)
     */
    public TranslationResponse get(String text, String targetLang, String sourceLang, boolean ignoreTtl) {
        return lookup(keyOf(List.of(text), targetLang, sourceLang), ignoreTtl);
    }

    /**
     * Retrieves a translation response for an ordered list of text segments.
     *
     * @param texts      the input text segments
     * @param targetLang the target language code
     * @param sourceLang the source language code, or null
     * @return the cached response, or null if not found or expired
     */
    public TranslationResponse get(List<String> texts, String targetLang, String sourceLang) {
        return lookup(keyOf(texts, targetLang, sourceLang), false);
    }

    /**
     * Stores a translation response for a single text in the cache.
     *
     * @param text       the input text
     * @param targetLang the target language code
     * @param sourceLang the source language code, or null
     * @param response   the translation response to cache
     */
    public void put(String text, String targetLang, String sourceLang, TranslationResponse response) {
        put(List.of(text), targetLang, sourceLang, response);
    }

    /**
     * Stores a translation response for an ordered list of text segments.
     * <p>
     * Automatically evicts the least-recently-used entry if the cache is full, using O(1) LRU policy.
     * Saves to disk if persistence is enabled.
     * </p>
     *
     * @param texts      the input text segments
     * @param targetLang the target language code
     * @param sourceLang the source language code, or null
     * @param response   the translation response to cache
     */
    public void put(List<String> texts, String targetLang, String sourceLang, TranslationResponse response) {
        String key = keyOf(texts, targetLang, sourceLang);
        cache.put(key, new CacheEntry(response, clock.millis()));
        saveCacheToDisk();
        if (shouldLog()) {
            logger.debug("Cached translation for key: {}", key);
        }
    }

    /**
     * Removes all entries, resets the hit/miss counters and deletes the persistent cache file, if any.
     * <p>
     * The cache remains usable afterwards; use {@link #close()} to release its cleanup thread.
     * </p>
     */
    public void clear() {
        cache.clear();
        cacheHits.set(0);
        cacheMisses.set(0);
        deletePersistentCache();
    }

    /**
     * Stops the background cleanup thread. Cached entries are kept and the cache stays readable,
     * but expired entries are then only removed when they are looked up.
     * <p>
     * Calling this method more than once has no effect.
     * </p>
     */
    @Override
    public void close() {
        if (cleanupScheduler == null) {
            return;
        }
        cleanupScheduler.shutdown();
        try {
            if (!cleanupScheduler.awaitTermination(SCHEDULER_SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                logger.warn("Cleanup scheduler did not terminate in {}s, forcing shutdown", SCHEDULER_SHUTDOWN_TIMEOUT_SECONDS);
                cleanupScheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            cleanupScheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Retrieves all cache entries.
     *
     * @return an unmodifiable list of cache entries
     */
    public List<CacheEntry> getAllCache() {
        synchronized (cache) {
            return List.copyOf(cache.values());
        }
    }

    /**
     * Calculates the cache hit ratio.
     *
     * @return the hit ratio, or 0.0 if no accesses
     */
    public double getCacheHitRatio() {
        long hits = cacheHits.get();
        long total = hits + cacheMisses.get();
        return total == 0 ? 0.0 : (double) hits / total;
    }

    /**
     * Returns the number of cache hits.
     *
     * @return the total cache hits
     */
    public long getCacheHits() {
        return cacheHits.get();
    }

    /**
     * Returns the number of cache misses.
     *
     * @return the total cache misses
     */
    public long getCacheMisses() {
        return cacheMisses.get();
    }

    /**
     * Returns the current cache size.
     *
     * @return the number of entries in the cache
     */
    public int getCacheSize() {
        return cache.size();
    }

    /**
     * Returns the maximum cache size.
     *
     * @return the maximum number of entries
     */
    public int getMaxCacheSize() {
        return maxCacheSize;
    }

    /**
     * Builds the cache key for a request.
     * <p>
     * Each segment is digested together with its length so that different segmentations of the
     * same characters produce different keys. Language codes are compared case-insensitively.
     * </p>
     */
    private static String keyOf(List<String> texts, String targetLang, String sourceLang) {
        Objects.requireNonNull(targetLang, "Target language must not be null");
        MessageDigest digest = newKeyDigest();
        for (String text : texts) {
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            digest.update(bytes);
        }
        String source = sourceLang == null ? "" : sourceLang.toUpperCase(Locale.ROOT);
        return HexFormat.of().formatHex(digest.digest()) + ':' + targetLang.toUpperCase(Locale.ROOT) + ':' + source;
    }

    private static MessageDigest newKeyDigest() {
        try {
            return MessageDigest.getInstance(KEY_DIGEST_ALGORITHM);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(KEY_DIGEST_ALGORITHM + " is required by the Java platform but is unavailable", e);
        }
    }

    private TranslationResponse lookup(String key, boolean ignoreTtl) {
        CacheEntry entry = cache.get(key);
        if (entry == null) {
            return miss("Cache miss for key: {}", key);
        }
        if (!ignoreTtl && isExpired(entry, clock.millis())) {
            cache.remove(key, entry);
            return miss("Cache miss (expired) for key: {}", key);
        }
        cacheHits.incrementAndGet();
        if (shouldLog()) {
            logger.debug("Cache hit for key: {}", key);
        }
        return entry.response();
    }

    private TranslationResponse miss(String logMessage, String key) {
        cacheMisses.incrementAndGet();
        if (shouldLog()) {
            logger.debug(logMessage, key);
        }
        return null;
    }

    private boolean isExpired(CacheEntry entry, long nowMillis) {
        return ttlMillis > 0 && nowMillis - entry.timestamp() > ttlMillis;
    }

    private ScheduledExecutorService startCleanupScheduler(long intervalMillis) {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name(CLEANUP_THREAD_NAME).factory());
        scheduler.scheduleAtFixedRate(this::evictExpiredEntries, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
        logger.debug("Started cache cleanup scheduler with interval {}ms", intervalMillis);
        return scheduler;
    }

    /**
     * Evicts expired cache entries based on TTL.
     */
    private void evictExpiredEntries() {
        long now = clock.millis();
        boolean removed;
        synchronized (cache) {
            removed = cache.values().removeIf(entry -> isExpired(entry, now));
        }
        if (removed) {
            saveCacheToDisk();
            logger.debug("Evicted expired cache entries, current size: {}", getCacheSize());
        }
    }

    /**
     * Loads the persistent cache from disk, if persistence is enabled and a cache file exists.
     * A missing or unreadable file leaves the cache empty.
     */
    private void loadCacheFromDisk() {
        if (persistentCachePath == null || Files.notExists(persistentCachePath)) {
            return;
        }
        try {
            Map<String, CacheEntry> loadedCache = objectMapper.readValue(persistentCachePath.toFile(), PERSISTED_CACHE_TYPE);
            cache.putAll(loadedCache);
            logger.info("Loaded {} entries from persistent cache at {}", loadedCache.size(), persistentCachePath);
        } catch (IOException e) {
            logger.error("Failed to load persistent cache from {}", persistentCachePath, e);
        }
    }

    /**
     * Saves the cache to disk, if persistence is enabled. Persistence is best effort: a failure
     * is logged and the in-memory cache keeps working.
     */
    private void saveCacheToDisk() {
        if (persistentCachePath == null) {
            return;
        }
        try {
            Path parent = persistentCachePath.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            // Write to a sibling file and swap it in, so an interrupted write never truncates the cache file.
            Path temporary = persistentCachePath.resolveSibling(persistentCachePath.getFileName() + TEMPORARY_SUFFIX);
            synchronized (cache) {
                objectMapper.writeValue(temporary.toFile(), cache);
                Files.move(temporary, persistentCachePath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            logger.error("Failed to save persistent cache to {}", persistentCachePath, e);
        }
    }

    /**
     * Deletes the persistent cache file, if persistence is enabled.
     */
    private void deletePersistentCache() {
        if (persistentCachePath == null) {
            return;
        }
        try {
            Files.deleteIfExists(persistentCachePath);
        } catch (IOException e) {
            logger.error("Failed to delete persistent cache file at {}", persistentCachePath, e);
        }
    }

    /**
     * Determines if logging is needed based on access frequency.
     *
     * @return true if logging is required
     */
    private boolean shouldLog() {
        return accessCount.incrementAndGet() % LOG_FREQUENCY == 0;
    }

    /**
     * Record for a cache entry.
     *
     * @param response  the cached translation response
     * @param timestamp the entry creation time in milliseconds
     */
    public record CacheEntry(TranslationResponse response, long timestamp) {
    }
}
