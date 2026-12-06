package com.java.vidigal.code.test;

import com.java.vidigal.code.DeepLPlugin;
import com.java.vidigal.code.client.DeepLClient;
import com.java.vidigal.code.exception.DeepLException;
import com.java.vidigal.code.language.LanguageRegistry;
import com.java.vidigal.code.request.Translation;
import com.java.vidigal.code.request.TranslationRequest;
import com.java.vidigal.code.request.TranslationResponse;
import com.java.vidigal.code.utilities.config.DeepLConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Tests for the {@link DeepLPlugin} facade: input and language validation, synchronous, asynchronous
 * and batch translation, and the cache/monitoring/lifecycle helpers. The API client is a test
 * double; the language registry is the real one.
 */
@ExtendWith(MockitoExtension.class)
class DeepLPluginTest {

    @Mock
    private DeepLClient deepLClient;

    private DeepLPlugin plugin;

    private static TranslationResponse responseOf(String... texts) {
        return new TranslationResponse(List.of(texts).stream().map(text -> new Translation(text, "EN")).toList());
    }

    private static DeepLConfig config(boolean cacheEnabled) {
        return DeepLConfig.builder()
                .apiUrl("https://api-free.deepl.com/v2/translate")
                .authKey("test-auth-key")
                .enableCache(cacheEnabled)
                .build();
    }

    private TranslationRequest sentRequest() throws DeepLException {
        ArgumentCaptor<TranslationRequest> captor = ArgumentCaptor.forClass(TranslationRequest.class);
        verify(deepLClient).translate(captor.capture());
        return captor.getValue();
    }

    @BeforeEach
    void setUp() {
        plugin = new DeepLPlugin(deepLClient, new LanguageRegistry());
    }

    @Test
    void shouldTranslateTextWithAutoDetectedSource() throws Exception {
        when(deepLClient.translate(any())).thenReturn(responseOf("Hola"));

        assertEquals("Hola", plugin.translateText("Hello", "ES"));

        TranslationRequest request = sentRequest();
        assertEquals(List.of("Hello"), request.getTextSegments());
        assertEquals("ES", request.getTargetLang());
        assertNull(request.getSourceLang());
    }

    @Test
    void shouldTranslateTextWithExplicitSource() throws Exception {
        when(deepLClient.translate(any())).thenReturn(responseOf("Hola"));

        assertEquals("Hola", plugin.translateText("Hello", "ES", "EN"));

        assertEquals("EN", sentRequest().getSourceLang());
    }

    @Test
    void shouldAcceptLanguageCodesInAnyCase() throws Exception {
        when(deepLClient.translate(any())).thenReturn(responseOf("Hola"));

        assertEquals("Hola", plugin.translate("Hello", "es"));

        assertEquals("es", sentRequest().getTargetLang());
    }

    @Test
    void shouldTreatBlankSourceLanguageAsAutoDetection() throws Exception {
        when(deepLClient.translate(any())).thenReturn(responseOf("Hola"));

        plugin.translateText("Hello", "ES", "  ");

        assertNull(sentRequest().getSourceLang());
    }

    @Test
    void shouldThrowExceptionForUnsupportedTargetLang() {
        DeepLException exception = assertThrows(DeepLException.class, () -> plugin.translateText("Hello", "XX"));

        assertEquals("Unsupported target language: XX", exception.getMessage());
        verifyNoInteractions(deepLClient);
    }

    @Test
    void shouldThrowExceptionForUnsupportedSourceLang() {
        DeepLException exception = assertThrows(DeepLException.class, () -> plugin.translateText("Hello", "ES", "XX"));

        assertEquals("Unsupported source language: XX", exception.getMessage());
        verifyNoInteractions(deepLClient);
    }

    @Test
    void shouldRejectInvalidTextAndTargetLanguage() {
        assertThrows(IllegalArgumentException.class, () -> plugin.translateText(null, "ES"));
        assertThrows(IllegalArgumentException.class, () -> plugin.translateText("  ", "ES"));
        assertThrows(IllegalArgumentException.class, () -> plugin.translateText("Hello", null));
        assertThrows(IllegalArgumentException.class, () -> plugin.translateText("Hello", " "));
        assertThrows(IllegalArgumentException.class, () -> plugin.translateTextAsync("", "ES"));
        verifyNoInteractions(deepLClient);
    }

    @Test
    void shouldFailWhenApiReturnsNoTranslations() throws Exception {
        when(deepLClient.translate(any())).thenReturn(new TranslationResponse(List.of()));

        DeepLException exception = assertThrows(DeepLException.class, () -> plugin.translateText("Hello", "ES"));

        assertEquals("No translations returned", exception.getMessage());
    }

    @Test
    void shouldTranslateBatchPreservingOrder() throws Exception {
        when(deepLClient.translate(any())).thenReturn(responseOf("Hola", "Mundo"));

        assertEquals(List.of("Hola", "Mundo"), plugin.translateBatch(List.of("Hello", "World"), "ES", "EN"));

        TranslationRequest request = sentRequest();
        assertEquals(List.of("Hello", "World"), request.getTextSegments());
        assertEquals("EN", request.getSourceLang());
    }

    @Test
    void shouldRejectInvalidBatches() {
        List<String> emptyBatch = List.of();
        List<String> oversizedBatch = Collections.nCopies(51, "Hello");
        List<String> batchWithBlankText = List.of("Hello", " ");

        assertThrows(IllegalArgumentException.class, () -> plugin.translateBatch(null, "ES", null));
        assertThrows(IllegalArgumentException.class, () -> plugin.translateBatch(emptyBatch, "ES", null));
        assertThrows(IllegalArgumentException.class, () -> plugin.translateBatch(oversizedBatch, "ES", null));
        assertThrows(IllegalArgumentException.class, () -> plugin.translateBatch(batchWithBlankText, "ES", null));
        assertThrows(IllegalArgumentException.class, () -> plugin.translateBatchAsync(emptyBatch, "ES", null));
        verifyNoInteractions(deepLClient);
    }

    @Test
    void shouldAcceptBatchOfMaximumSize() throws Exception {
        List<String> batch = Collections.nCopies(50, "Hello");
        when(deepLClient.translate(any())).thenReturn(responseOf(Collections.nCopies(50, "Hola").toArray(String[]::new)));

        assertEquals(50, plugin.translateBatch(batch, "ES", null).size());
    }

    @Test
    void shouldFailWhenBatchTranslationCountDoesNotMatch() throws Exception {
        when(deepLClient.translate(any())).thenReturn(responseOf("Hola"));
        List<String> texts = List.of("Hello", "World");

        DeepLException exception = assertThrows(DeepLException.class, () -> plugin.translateBatch(texts, "ES", null));

        assertEquals("Invalid translation count: expected 2, got 1", exception.getMessage());
    }

    @Test
    void shouldTranslateTextAsync() throws Exception {
        when(deepLClient.translateAsync(any())).thenReturn(CompletableFuture.completedFuture(responseOf("Hola")));

        assertEquals("Hola", plugin.translateTextAsync("Hello", "ES").get());
        assertEquals("Hola", plugin.translateTextAsync("Hello", "ES", "EN").get());
    }

    @Test
    void shouldTranslateBatchAsync() throws Exception {
        when(deepLClient.translateAsync(any()))
                .thenReturn(CompletableFuture.completedFuture(responseOf("Hola", "Mundo")));

        assertEquals(List.of("Hola", "Mundo"), plugin.translateBatchAsync(List.of("Hello", "World"), "ES", null).get());
    }

    @Test
    void shouldCompleteAsyncExceptionallyWhenResponseIsUnusable() throws Exception {
        when(deepLClient.translateAsync(any()))
                .thenReturn(CompletableFuture.completedFuture(new TranslationResponse(null)));
        CompletableFuture<String> single = plugin.translateTextAsync("Hello", "ES");
        CompletableFuture<List<String>> batch = plugin.translateBatchAsync(List.of("Hello"), "ES", null);

        assertInstanceOf(DeepLException.class, assertThrows(ExecutionException.class, single::get).getCause());
        assertInstanceOf(DeepLException.class, assertThrows(ExecutionException.class, batch::get).getCause());
    }

    @Test
    void shouldPropagateClientFailureFromAsyncTranslation() throws Exception {
        DeepLException failure = new DeepLException("Service temporarily unavailable");
        when(deepLClient.translateAsync(any())).thenReturn(CompletableFuture.failedFuture(failure));
        CompletableFuture<String> future = plugin.translateTextAsync("Hello", "ES");

        assertSame(failure, assertThrows(ExecutionException.class, future::get).getCause());
    }

    @Test
    void shouldExposeNoCacheOrStatsForCustomClient() {
        assertSame(deepLClient, plugin.getClient());
        assertTrue(plugin.getAllCache().isEmpty());
        assertNull(plugin.getMonitoringStats());
        plugin.clearCache();
        verifyNoInteractions(deepLClient);
    }

    @Test
    void shouldCloseClientOnShutdown() {
        plugin.shutdown();

        verify(deepLClient).close();
    }

    @Test
    void shouldExposeCacheAndStatsOfDefaultClient() {
        try (DeepLPlugin cachingPlugin = new DeepLPlugin(config(true))) {
            assertTrue(cachingPlugin.getAllCache().isEmpty());
            assertNotNull(cachingPlugin.getMonitoringStats().cacheStats());
            cachingPlugin.clearCache();
        }
        try (DeepLPlugin plainPlugin = new DeepLPlugin("https://api-free.deepl.com/v2/translate", "test-auth-key")) {
            assertTrue(plainPlugin.getAllCache().isEmpty());
            assertNull(plainPlugin.getMonitoringStats().cacheStats());
        }
    }

    @Test
    void shouldUseDefaultRegistryWhenNoneIsGiven() {
        try (DeepLPlugin defaultRegistryPlugin = new DeepLPlugin(config(false), null)) {
            assertThrows(DeepLException.class, () -> defaultRegistryPlugin.translateText("Hello", "XX"));
        }
    }

    @Test
    void shouldRejectMissingDependencies() {
        LanguageRegistry registry = new LanguageRegistry();
        assertThrows(IllegalArgumentException.class, () -> new DeepLPlugin((DeepLConfig) null));
        assertThrows(IllegalArgumentException.class, () -> new DeepLPlugin((DeepLClient) null, registry));
    }
}
