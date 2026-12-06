package com.java.vidigal.code.test.config;

import com.java.vidigal.code.utilities.config.DeepLConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for {@link DeepLConfig#fromProperties()} using system properties.
 */
class DeepLConfigTest {

    private static final String API_URL = "https://api-free.deepl.com/v2/translate";

    private final Set<String> definedProperties = new HashSet<>();

    private void define(String key, String value) {
        definedProperties.add(key);
        System.setProperty(key, value);
    }

    private void defineRequired() {
        define("deepl.api.url", API_URL);
        define("deepl.auth.key", "test-auth-key");
    }

    @AfterEach
    void clearProperties() {
        definedProperties.forEach(System::clearProperty);
    }

    @Test
    void shouldLoadEverySupportedProperty() {
        defineRequired();
        define("deepl.connection.timeout", "1500");
        define("deepl.socket.timeout", "2500");
        define("deepl.max.requests.per.second", "7");
        define("deepl.max.retries", "2");
        define("deepl.rate.limit.cooldown", "250");
        define("deepl.retry.enabled", "false");
        define("deepl.cache.enabled", "true");
        define("deepl.persistent.cache.enabled", "true");
        define("deepl.persistent.cache.path", "target/props-cache.json");
        define("deepl.closed.thread.auto", "true");
        define("deepl.cache.ttl.millis", "60000");
        define("deepl.cleanup.interval.millis", "30000");
        define("deepl.track.instances", "true");

        DeepLConfig config = DeepLConfig.fromProperties();

        assertEquals(API_URL, config.getApiUrl());
        assertEquals("test-auth-key", config.getAuthKey());
        assertEquals(1500, config.getConnectionTimeout());
        assertEquals(2500, config.getSocketTimeout());
        assertEquals(7, config.getMaxRequestsPerSecond());
        assertEquals(2, config.getMaxRetries());
        assertEquals(250, config.getRateLimitCooldown());
        assertFalse(config.isRetryEnabled());
        assertTrue(config.isCacheEnabled());
        assertTrue(config.isPersistentCacheEnabled());
        assertEquals("target/props-cache.json", config.getPersistentCachePath());
        assertTrue(config.isClosedThreadAuto());
        assertEquals(60000, config.getCacheTtlMillis());
        assertEquals(30000, config.getCleanupIntervalMillis());
        assertTrue(config.isTrackInstances());
    }

    @Test
    void shouldFallBackToDefaultsForUnsetProperties() {
        defineRequired();

        DeepLConfig config = DeepLConfig.fromProperties();
        DeepLConfig defaults = DeepLConfig.builder().apiUrl(API_URL).authKey("test-auth-key").build();

        assertEquals(defaults.getConnectionTimeout(), config.getConnectionTimeout());
        assertEquals(defaults.getMaxRetries(), config.getMaxRetries());
        assertEquals(defaults.isCacheEnabled(), config.isCacheEnabled());
        assertEquals(defaults.isRetryEnabled(), config.isRetryEnabled());
    }

    @Test
    void shouldNameTheOffendingPropertyWhenANumberIsMalformed() {
        defineRequired();
        define("deepl.max.retries", "three");

        IllegalArgumentException exception = assertThrows(IllegalArgumentException.class, DeepLConfig::fromProperties);

        assertTrue(exception.getMessage().contains("deepl.max.retries"), exception.getMessage());
    }

    @Test
    void shouldRejectOutOfRangeValues() {
        defineRequired();
        define("deepl.max.retries", "99");

        assertThrows(IllegalArgumentException.class, DeepLConfig::fromProperties);
    }
}
