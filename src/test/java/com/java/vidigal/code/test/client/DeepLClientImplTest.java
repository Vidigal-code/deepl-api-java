package com.java.vidigal.code.test.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.java.vidigal.code.client.DeepLClientImpl;
import com.java.vidigal.code.exception.DeepLApiException;
import com.java.vidigal.code.exception.DeepLException;
import com.java.vidigal.code.request.TranslationRequest;
import com.java.vidigal.code.request.TranslationResponse;
import com.java.vidigal.code.utilities.config.DeepLConfig;
import com.java.vidigal.code.utilities.config.DeepLConfigBuilder;
import com.java.vidigal.code.utilities.config.ExponentialBackoffStrategy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Tests for {@link DeepLClientImpl} through its public interface. Only the HTTP transport is
 * replaced by a test double; JSON processing, caching, retries, rate limiting and the circuit
 * breaker are the real implementations.
 */
@ExtendWith(MockitoExtension.class)
class DeepLClientImplTest {

    private static final String API_URL = "https://api-free.deepl.com/v2/translate";
    private static final String AUTH_KEY = "test-auth-key";
    private static final String HOLA_BODY =
            "{\"translations\": [{\"text\": \"Hola\", \"detected_source_language\": \"EN\"}]}";
    private static final int CIRCUIT_FAILURE_THRESHOLD = 5;

    @Mock
    private HttpClient httpClient;

    private DeepLClientImpl client;

    private static DeepLConfigBuilder configBuilder() {
        return DeepLConfig.builder()
                .apiUrl(API_URL)
                .authKey(AUTH_KEY)
                .maxRequestsPerSecond(100)
                .maxRetries(1)
                .retryStrategy(new ExponentialBackoffStrategy(1, 2.0, 5));
    }

    private static TranslationRequest request(String... texts) {
        return new TranslationRequest(List.of(texts), "ES", null);
    }

    @SuppressWarnings("unchecked")
    private static HttpResponse<String> response(int status, String body) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        if (body != null) {
            when(response.body()).thenReturn(body);
        }
        return response;
    }

    private static HttpResponse<String> errorResponse(int status) {
        return response(status, null);
    }

    private void respondWith(HttpResponse<?> first, HttpResponse<?>... next) throws Exception {
        var stubbing = doReturn(first);
        for (HttpResponse<?> response : next) {
            stubbing = stubbing.doReturn(response);
        }
        stubbing.when(httpClient).send(any(HttpRequest.class), any());
    }

    private void verifyRequestsSent(int count) throws Exception {
        verify(httpClient, times(count)).send(any(HttpRequest.class), any());
    }

    @BeforeEach
    void setUp() {
        client = new DeepLClientImpl(configBuilder().build(), httpClient, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        client.close();
        Thread.interrupted(); // never leak an interrupt flag into the next test
    }

    @Test
    void shouldTranslateSuccessfully() throws Exception {
        respondWith(response(200, HOLA_BODY));

        TranslationResponse response = client.translate(request("Hello"));

        assertEquals("Hola", response.getTranslations().getFirst().getText());
        assertEquals("EN", response.getTranslations().getFirst().getDetectedSourceLanguage());
        verifyRequestsSent(1);
    }

    @Test
    void shouldSendAuthenticatedJsonPostToConfiguredUrl() throws Exception {
        respondWith(response(200, HOLA_BODY));

        client.translate(request("Hello"));

        ArgumentCaptor<HttpRequest> sent = ArgumentCaptor.forClass(HttpRequest.class);
        verify(httpClient).send(sent.capture(), any());
        HttpRequest httpRequest = sent.getValue();
        assertEquals(API_URL, httpRequest.uri().toString());
        assertEquals("POST", httpRequest.method());
        assertEquals("DeepL-Auth-Key " + AUTH_KEY, httpRequest.headers().firstValue("Authorization").orElseThrow());
        assertEquals("application/json", httpRequest.headers().firstValue("Content-Type").orElseThrow());
    }

    @Test
    void shouldIgnoreUnknownFieldsInApiResponse() throws Exception {
        respondWith(response(200,
                "{\"translations\": [{\"text\": \"Hola\", \"billed_characters\": 5}], \"extra\": true}"));

        assertEquals("Hola", client.translate(request("Hello")).getTranslations().getFirst().getText());
    }

    @Test
    void shouldRetryOnRecoverableStatusAndSucceed() throws Exception {
        respondWith(errorResponse(429), response(200, HOLA_BODY));

        TranslationResponse response = client.translate(request("Hello"));

        assertEquals("Hola", response.getTranslations().getFirst().getText());
        verifyRequestsSent(2);
        DeepLClientImpl.MonitoringStats stats = client.getMonitoringStats();
        assertEquals(1, stats.successCount());
        assertEquals(0, stats.failureCount());
        assertEquals(1L, stats.errorTypeCounts().get("HTTP_429"));
    }

    @Test
    void shouldFailOnceAfterRetriesAreExhausted() throws Exception {
        respondWith(errorResponse(500));

        DeepLApiException exception = assertThrows(DeepLApiException.class, () -> client.translate(request("Hello")));

        assertEquals(500, exception.getStatusCode());
        verifyRequestsSent(2); // first attempt + maxRetries(1)
        DeepLClientImpl.MonitoringStats stats = client.getMonitoringStats();
        assertEquals(0, stats.successCount());
        assertEquals(1, stats.failureCount(), "A request that exhausts its retries is a single failure");
        assertEquals(2L, stats.errorTypeCounts().get("HTTP_500"));
    }

    @Test
    void shouldNotRetryNonRecoverableStatus() throws Exception {
        respondWith(errorResponse(403));

        DeepLApiException exception = assertThrows(DeepLApiException.class, () -> client.translate(request("Hello")));

        assertEquals(403, exception.getStatusCode());
        verifyRequestsSent(1);
    }

    @Test
    void shouldNotRetryWhenRetryIsDisabled() throws Exception {
        client.reloadConfig(configBuilder().enableRetry(false).build());
        respondWith(errorResponse(503));

        assertThrows(DeepLApiException.class, () -> client.translate(request("Hello")));

        verifyRequestsSent(1);
    }

    @Test
    void shouldRetryIoFailureAndReportItAsDeepLException() throws Exception {
        IOException networkDown = new IOException("connection reset");
        doThrow(networkDown).when(httpClient).send(any(HttpRequest.class), any());

        DeepLException exception = assertThrows(DeepLException.class, () -> client.translate(request("Hello")));

        assertEquals(networkDown, exception.getCause());
        verifyRequestsSent(2);
        assertEquals(2L, client.getMonitoringStats().errorTypeCounts().get("IOException"));
    }

    @Test
    void shouldNotRetryMalformedApiResponse() throws Exception {
        respondWith(response(200, "not json"));

        DeepLException exception = assertThrows(DeepLException.class, () -> client.translate(request("Hello")));

        assertEquals("Failed to parse DeepL API response", exception.getMessage());
        verifyRequestsSent(1);
    }

    @Test
    void shouldHandleInterruptedException() throws Exception {
        doThrow(new InterruptedException("Interrupted")).when(httpClient).send(any(HttpRequest.class), any());

        DeepLException exception = assertThrows(DeepLException.class, () -> client.translate(request("Hello")));

        assertEquals("Translation interrupted", exception.getMessage());
        assertTrue(Thread.currentThread().isInterrupted(), "The interrupt flag must be restored");
        verifyRequestsSent(1);
    }

    @Test
    void shouldTranslateAsyncSuccessfully() throws Exception {
        respondWith(response(200, HOLA_BODY));

        TranslationResponse response = client.translateAsync(request("Hello")).get();

        assertEquals("Hola", response.getTranslations().getFirst().getText());
        verifyRequestsSent(1);
    }

    @Test
    void shouldFailAsyncWithDeepLExceptionWithoutRetryingNonRecoverableStatus() throws Exception {
        respondWith(errorResponse(403));

        ExecutionException exception = assertThrows(ExecutionException.class,
                () -> client.translateAsync(request("Hello")).get());

        DeepLApiException cause = assertInstanceOf(DeepLApiException.class, exception.getCause());
        assertEquals(403, cause.getStatusCode());
        verifyRequestsSent(1);
    }

    @Test
    void shouldRejectTranslationsAfterClientIsClosed() {
        client.close();

        DeepLException sync = assertThrows(DeepLException.class, () -> client.translate(request("Hello")));
        assertEquals("Client is closed", sync.getMessage());

        ExecutionException exception = assertThrows(ExecutionException.class,
                () -> client.translateAsync(request("Hello")).get());

        assertInstanceOf(DeepLException.class, exception.getCause());
        verifyNoInteractions(httpClient);
    }

    @Test
    void shouldServeRepeatedRequestFromCache() throws Exception {
        client.reloadConfig(configBuilder().enableCache(true).build());
        respondWith(response(200, HOLA_BODY));

        client.translate(request("Hello"));
        TranslationResponse cached = client.translate(request("Hello"));

        assertEquals("Hola", cached.getTranslations().getFirst().getText());
        verifyRequestsSent(1);
        DeepLClientImpl.CacheMonitoringStats cacheStats = client.getMonitoringStats().cacheStats();
        assertEquals(1, cacheStats.cacheHits());
        assertEquals(1, cacheStats.cacheSize());
    }

    @Test
    void shouldNotShareCacheEntriesBetweenDifferentRequests() throws Exception {
        client.reloadConfig(configBuilder().enableCache(true).build());
        respondWith(response(200, HOLA_BODY));

        client.translate(request("Aa"));
        client.translate(request("BB"));          // same String.hashCode() as "Aa"
        client.translate(request("ab", "c"));
        client.translate(request("a", "bc"));     // same characters, different segments

        verifyRequestsSent(4);
    }

    @Test
    void shouldOpenCircuitAfterConsecutiveFailuresButStillServeCachedTranslations() throws Exception {
        client.reloadConfig(configBuilder().enableCache(true).enableRetry(false).build());
        respondWith(response(200, HOLA_BODY));
        client.translate(request("Hello"));

        respondWith(errorResponse(500));
        for (int i = 0; i < CIRCUIT_FAILURE_THRESHOLD; i++) {
            assertThrows(DeepLApiException.class, () -> client.translate(request("Other")));
        }

        DeepLException rejected = assertThrows(DeepLException.class, () -> client.translate(request("Other")));
        assertEquals("Service temporarily unavailable", rejected.getMessage());
        assertEquals("Hola", client.translate(request("Hello")).getTranslations().getFirst().getText());
        verifyRequestsSent(1 + CIRCUIT_FAILURE_THRESHOLD);
    }

    @Test
    void shouldNotOpenCircuitForRejectedRequests() throws Exception {
        client.reloadConfig(configBuilder().enableRetry(false).build());
        respondWith(errorResponse(403));

        for (int i = 0; i <= CIRCUIT_FAILURE_THRESHOLD; i++) {
            DeepLApiException exception = assertThrows(DeepLApiException.class, () -> client.translate(request("Hello")));
            assertEquals(403, exception.getStatusCode(), "The real error must stay visible");
        }
        assertEquals(CIRCUIT_FAILURE_THRESHOLD + 1L, client.getMonitoringStats().failureCount());
    }

    @Test
    void shouldCreateAndRemoveCacheWhenConfigIsReloaded() {
        assertNull(client.getCache(), "Caching is disabled by default");

        client.reloadConfig(configBuilder().enableCache(true).build());
        assertNotNull(client.getCache());

        client.reloadConfig(configBuilder().enableCache(false).build());
        assertNull(client.getCache());
        assertNull(client.getMonitoringStats().cacheStats());
    }

    @Test
    void shouldRejectNullConfiguration() {
        ObjectMapper objectMapper = new ObjectMapper();
        assertThrows(IllegalArgumentException.class, () -> new DeepLClientImpl(null));
        assertThrows(IllegalArgumentException.class, () -> new DeepLClientImpl(null, httpClient, objectMapper));
        assertThrows(IllegalArgumentException.class, () -> client.reloadConfig(null));
    }

    @Test
    void shouldReturnEmptyMonitoringStatsInitially() {
        DeepLClientImpl.MonitoringStats stats = client.getMonitoringStats();

        assertEquals(0, stats.successCount());
        assertEquals(0, stats.failureCount());
        assertEquals(0.0, stats.averageLatencyMillis());
        assertTrue(stats.errorTypeCounts().isEmpty());
        assertEquals(100, stats.rateLimiterStats().capacity());
    }

    @Test
    void shouldCloseOwnedResourcesIdempotently() {
        DeepLClientImpl owning = new DeepLClientImpl(
                configBuilder().enableCache(true).trackInstances(true).closedThreadAuto(true).build());

        owning.close();
        owning.shutdown();

        assertNotNull(owning.getCache(), "Closing stops background work but keeps the cache readable");
    }
}
