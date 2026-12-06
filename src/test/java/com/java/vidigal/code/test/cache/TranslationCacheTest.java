package com.java.vidigal.code.test.cache;

import com.java.vidigal.code.request.Translation;
import com.java.vidigal.code.request.TranslationResponse;
import com.java.vidigal.code.utilities.cache.TranslationCache;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the {@link TranslationCache} class, verifying caching, eviction, thread safety,
 * and persistent storage functionality.
 * <p>
 * Uses a fixed {@link Clock} for deterministic time-based tests.
 */
class TranslationCacheTest {

    private final String persistentCachePath = "target/test-cache.json";
    private TranslationCache cache;
    private Clock fixedClock;

    /**
     * Sets up the test environment before each test. Initializes a fixed clock for deterministic
     * time-based tests, creates a new cache instance, and ensures the persistent cache file is deleted.
     */
    @BeforeEach
    void setUp() {
        fixedClock = Clock.fixed(Instant.now(), ZoneId.systemDefault());
        File targetDir = new File("target");
        if (!targetDir.exists()) {
            assertTrue(targetDir.mkdirs(), "Failed to create target directory");
        }
        cache = new TranslationCache(100, 2, false, null, fixedClock);
    }

    /**
     * Cleans up after each test by clearing and closing the cache and deleting the persistent cache file.
     */
    @AfterEach
    void tearDown() {
        cache.clear();
        cache.close();
        File cacheFile = new File(persistentCachePath);
        if (cacheFile.exists()) {
            assertTrue(cacheFile.delete(), "Failed to delete persistent cache file");
        }
    }

    /**
     * Tests that a translation response can be cached and retrieved successfully, verifying
     * cache hit counters and size.
     */
    @Test
    void shouldCacheAndRetrieveTranslation() {
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        cache.put("Hello", "ES", null, response);
        TranslationResponse retrieved = cache.get("Hello", "ES", null);

        assertNotNull(retrieved, "Retrieved response should not be null");
        assertEquals("Hola", retrieved.getTranslations().get(0).getText(), "Retrieved text should match");
        assertEquals(1, cache.getCacheHits(), "Cache hits should be 1");
        assertEquals(0, cache.getCacheMisses(), "Cache misses should be 0");
        assertEquals(1, cache.getCacheSize(), "Cache size should be 1");
    }

    /**
     * Tests that retrieving a non-cached translation returns null and increments the miss counter.
     */
    @Test
    void shouldReturnNullForNonCachedTranslation() {
        TranslationResponse retrieved = cache.get("Hello", "ES", null);
        assertNull(retrieved, "Non-cached response should be null");
        assertEquals(0, cache.getCacheHits(), "Cache hits should be 0");
        assertEquals(1, cache.getCacheMisses(), "Cache misses should be 1");
    }

    /**
     * Tests that an expired cache entry is evicted when retrieved after the TTL, resulting in a miss.
     */
    @Test
    void shouldEvictExpiredEntry() {
        MutableClock clock = new MutableClock(Instant.now());
        cache = new TranslationCache(100, 2, false, null, clock);
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        cache.put("Hello", "ES", null, response);

        clock.advanceMillis(100);
        assertNotNull(cache.get("Hello", "ES", null), "An entry exactly at its TTL is still valid");
        clock.advanceMillis(1);

        assertNull(cache.get("Hello", "ES", null), "Expired response should be null");
        assertEquals(1, cache.getCacheHits(), "Cache hits should be 1");
        assertEquals(1, cache.getCacheMisses(), "Cache misses should be 1");
        assertEquals(0, cache.getCacheSize(), "Cache size should be 0");
    }

    /**
     * Tests that the least recently used entry is evicted when the cache exceeds its maximum size.
     */
    @Test
    void shouldEvictLruWhenOverCapacity() {
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        cache.put("Text1", "ES", null, response);
        cache.put("Text2", "ES", null, response);
        cache.put("Text3", "ES", null, response);

        TranslationResponse retrieved = cache.get("Text1", "ES", null);
        assertNull(retrieved, "LRU entry should be evicted");
        assertEquals(2, cache.getCacheSize(), "Cache size should be 2");
    }

    /**
     * Tests thread safety by performing concurrent put and get operations, ensuring consistent cache state.
     *
     * @throws InterruptedException if the test is interrupted while waiting for threads to complete.
     */
    @Test
    void shouldHandleConcurrentAccess() throws InterruptedException {
        cache = new TranslationCache(3_600_000, 1000, false, null, fixedClock);
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        ExecutorService executor = Executors.newFixedThreadPool(10);
        CountDownLatch latch = new CountDownLatch(20);

        for (int i = 0; i < 10; i++) {
            executor.submit(() -> {
                cache.put("Hello", "ES", null, response);
                latch.countDown();
            });
            executor.submit(() -> {
                cache.get("Hello", "ES", null);
                latch.countDown();
            });
        }

        assertTrue(latch.await(5, TimeUnit.SECONDS), "All tasks should complete within 5 seconds");
        assertTrue(cache.getCacheHits() > 0, "At least one cache hit should occur");
        assertEquals(1, cache.getCacheSize(), "Cache should contain exactly one entry");
        executor.shutdown();
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS), "Executor should terminate");
    }

    /**
     * Tests that clearing the cache removes all entries and resets counters.
     */
    @Test
    void shouldClearCache() {
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        cache.put("Hello", "ES", null, response);
        cache.clear();

        assertEquals(0, cache.getCacheSize(), "Cache size should be 0 after clear");
        assertEquals(0, cache.getCacheHits(), "Cache hits should be 0 after clear");
        assertEquals(0, cache.getCacheMisses(), "Cache misses should be 0 after clear");
    }

    /**
     * Tests that the cache hit ratio is calculated correctly based on hits and misses.
     */
    @Test
    void shouldCalculateCacheHitRatio() {
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        cache.put("Hello", "ES", null, response);
        cache.get("Hello", "ES", null); // Hit
        cache.get("World", "ES", null); // Miss

        assertEquals(0.5, cache.getCacheHitRatio(), 0.01, "Cache hit ratio should be 0.5");
    }

    /**
     * Tests persistent cache functionality by saving an entry to disk, creating a new cache instance,
     * and verifying that the entry is loaded correctly.
     */
    @Test
    void shouldPersistAndLoadCache() {
        cache = new TranslationCache(3_600_000, 2, true, persistentCachePath, fixedClock);
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        cache.put("Hello", "ES", null, response);

        // Verify that the cache file was created
        File cacheFile = new File(persistentCachePath);
        assertTrue(cacheFile.exists(), "Cache file should exist after put");

        // Create a new cache instance to simulate restart
        TranslationCache newCache = new TranslationCache(3_600_000, 2, true, persistentCachePath, fixedClock);

        try (newCache) {
            TranslationResponse retrieved = newCache.get("Hello", "ES", null);
            assertNotNull(retrieved, "Retrieved response should not be null");
            assertEquals("Hola", retrieved.getTranslations().get(0).getText(), "Retrieved text should match");
            assertEquals(1, newCache.getCacheSize(), "New cache should contain one entry");
        }
    }

    /**
     * Tests that clearing the cache deletes the persistent cache file.
     */
    @Test
    void shouldClearPersistentCacheFile() {
        cache = new TranslationCache(3_600_000, 2, true, persistentCachePath, fixedClock);
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        cache.put("Hello", "ES", null, response);

        File cacheFile = new File(persistentCachePath);
        assertTrue(cacheFile.exists(), "Cache file should exist after put");
        cache.clear();
        assertFalse(cacheFile.exists(), "Cache file should be deleted after clear");
    }

    /**
     * Tests that texts sharing a {@link String#hashCode()} never share a cache entry.
     */
    @Test
    void shouldNotConfuseTextsWithEqualHashCodes() {
        assertEquals("Aa".hashCode(), "BB".hashCode(), "Precondition: the texts collide");
        cache.put("Aa", "ES", null, new TranslationResponse(List.of(new Translation("x", "EN"))));

        assertNull(cache.get("BB", "ES", null), "A different text must be a miss");
    }

    /**
     * Tests that the segmentation of a batch is part of the key, while language case is not.
     */
    @Test
    void shouldKeyBySegmentsAndCaseInsensitiveLanguages() {
        TranslationResponse response = new TranslationResponse(List.of(new Translation("x", "EN")));
        cache.put(List.of("ab", "c"), "ES", "EN", response);

        assertNull(cache.get(List.of("a", "bc"), "ES", "EN"), "Different segments must be a miss");
        assertNull(cache.get(List.of("ab", "c"), "ES", null), "A different source language must be a miss");
        assertNull(cache.get(List.of("ab", "c"), "FR", "EN"), "A different target language must be a miss");
        assertSame(response, cache.get(List.of("ab", "c"), "es", "en"), "Language codes are case-insensitive");
    }

    /**
     * Tests that an expired entry can still be read when TTL is explicitly ignored.
     */
    @Test
    void shouldReturnExpiredEntryWhenTtlIsIgnored() {
        MutableClock clock = new MutableClock(Instant.now());
        cache = new TranslationCache(100, 2, false, null, clock);
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        cache.put("Hello", "ES", null, response);

        clock.advanceMillis(101);

        assertSame(response, cache.get("Hello", "ES", null, true), "Ignoring TTL returns the stale entry");
        assertNull(cache.get("Hello", "ES", null), "Honouring TTL expires the entry");
        assertEquals(0, cache.getCacheSize(), "The expired entry is removed on lookup");
    }

    /**
     * Tests that the background cleanup removes expired entries without any lookup.
     *
     * @throws InterruptedException if the test is interrupted while waiting for the cleanup.
     */
    @Test
    void shouldRemoveExpiredEntriesInBackground() throws InterruptedException {
        MutableClock clock = new MutableClock(Instant.now());
        cache = new TranslationCache(100, 2, false, null, 20, clock);
        cache.put("Hello", "ES", null, new TranslationResponse(List.of(new Translation("Hola", "EN"))));

        clock.advanceMillis(101);

        // Cleanup passes run one after another, so the second pass starting means the first one finished.
        assertTrue(clock.awaitReadsFromOtherThreads(2), "The cleanup thread should run");
        assertEquals(0, cache.getCacheSize(), "The cleanup thread should evict the expired entry");
    }

    /**
     * Tests that the cache stays usable after being cleared and that closing is idempotent.
     */
    @Test
    void shouldRemainUsableAfterClearAndCloseIdempotently() {
        TranslationResponse response = new TranslationResponse(List.of(new Translation("Hola", "EN")));
        cache.clear();
        cache.put("Hello", "ES", null, response);

        cache.close();
        cache.close();

        assertSame(response, cache.get("Hello", "ES", null));
        assertEquals(2, cache.getMaxCacheSize());
        assertEquals(1, cache.getAllCache().size());
    }

    /**
     * Tests that a corrupt persistent cache file is ignored instead of preventing start-up.
     *
     * @throws IOException if the corrupt file cannot be written.
     */
    @Test
    void shouldStartEmptyWhenPersistentCacheFileIsCorrupt() throws IOException {
        Files.writeString(Path.of(persistentCachePath), "{not json");

        cache = new TranslationCache(3_600_000, 2, true, persistentCachePath, fixedClock);

        assertEquals(0, cache.getCacheSize());
    }

    /**
     * Tests that invalid constructor arguments are rejected.
     */
    @Test
    void shouldRejectInvalidArguments() {
        assertThrows(IllegalArgumentException.class, () -> new TranslationCache(-1, 2, false, null));
        assertThrows(IllegalArgumentException.class, () -> new TranslationCache(100, 0, false, null));
        assertThrows(IllegalArgumentException.class, () -> new TranslationCache(100, 2, true, " "));
        assertThrows(IllegalArgumentException.class, () -> new TranslationCache(100, 2, false, null, 0, fixedClock));
        assertThrows(NullPointerException.class, () -> new TranslationCache(100, 2, false, null, null));
    }

    /**
     * A clock whose time only moves when the test says so.
     */
    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;
        private volatile CountDownLatch pendingReads = new CountDownLatch(0);
        private volatile Thread observer;

        private MutableClock(Instant start) {
            this.now = new AtomicReference<>(start);
        }

        private void advanceMillis(long millis) {
            now.updateAndGet(instant -> instant.plusMillis(millis));
        }

        /**
         * Waits until threads other than the caller have read the time {@code reads} more times.
         */
        private boolean awaitReadsFromOtherThreads(int reads) throws InterruptedException {
            observer = Thread.currentThread();
            pendingReads = new CountDownLatch(reads);
            return pendingReads.await(5, TimeUnit.SECONDS);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            if (Thread.currentThread() != observer) {
                pendingReads.countDown();
            }
            return now.get();
        }
    }
}
