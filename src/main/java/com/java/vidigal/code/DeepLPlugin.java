package com.java.vidigal.code;

import com.java.vidigal.code.builder.TranslationRequestBuilder;
import com.java.vidigal.code.client.DeepLClient;
import com.java.vidigal.code.client.DeepLClientImpl;
import com.java.vidigal.code.exception.DeepLException;
import com.java.vidigal.code.language.LanguageRegistry;
import com.java.vidigal.code.request.Translation;
import com.java.vidigal.code.request.TranslationRequest;
import com.java.vidigal.code.request.TranslationResponse;
import com.java.vidigal.code.utilities.cache.TranslationCache;
import com.java.vidigal.code.utilities.config.DeepLConfig;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Function;

/**
 * A facade for simplified interaction with the DeepL translation API.
 * <p>
 * Provides high-level methods for synchronous and asynchronous translations, supporting single and
 * batch text operations. Integrates with {@link DeepLClient} for API communication,
 * {@link LanguageRegistry} for language validation, and supports caching and monitoring.
 * Ensures proper resource management and validation.
 * </p>
 * <p>Example usage:</p>
 * <pre>{@code
 * try (DeepLPlugin plugin = new DeepLPlugin("https://api.deepl.com/v2/translate", authKey)) {
 *     String translated = plugin.translateText("Bonjour", "EN", "FR"); // "Hello"
 * }
 * }</pre>
 *
 * @author Vidigal
 * @version 1.0
 * @since 1.0
 */
public class DeepLPlugin implements AutoCloseable {

    private static final int MAX_BATCH_SIZE = 50;
    private static final String TEXT_NOT_NULL_OR_EMPTY = "Text to translate must not be null or empty";
    private static final String TARGET_LANG_NOT_NULL_OR_EMPTY = "Target language must not be null or empty";
    private static final String TEXT_BATCH_NOT_NULL_OR_EMPTY = "Text batch to translate must not be null or empty";
    private final DeepLClient client;
    private final LanguageRegistry languageRegistry;

    /**
     * Constructs a {@code DeepLPlugin} with the specified API URL and authentication key.
     *
     * @param apiUrl  the DeepL API endpoint URL (e.g., "https://api.deepl.com/v2/translate")
     * @param authKey the authentication key for the DeepL API
     * @throws IllegalArgumentException if {@code apiUrl} or {@code authKey} is null or empty
     */
    public DeepLPlugin(String apiUrl, String authKey) {
        this(DeepLConfig.builder().apiUrl(apiUrl).authKey(authKey).build());
    }

    /**
     * Constructs a {@code DeepLPlugin} with a custom configuration.
     *
     * @param config the configuration for the DeepL client
     * @throws IllegalArgumentException if {@code config} is null
     */
    public DeepLPlugin(DeepLConfig config) {
        this(config, null);
    }

    /**
     * Constructs a {@code DeepLPlugin} with a custom configuration and language registry.
     *
     * @param config           the configuration for the DeepL client
     * @param languageRegistry the registry for validating supported languages, or null for default
     * @throws IllegalArgumentException if {@code config} is null
     */
    public DeepLPlugin(DeepLConfig config, LanguageRegistry languageRegistry) {
        this(new DeepLClientImpl(config), languageRegistry);
    }

    /**
     * Constructs a {@code DeepLPlugin} on top of an existing client.
     * <p>
     * Useful to plug in a custom {@link DeepLClient} implementation or supply a test double. The plugin takes ownership of the client: {@link #shutdown()} closes it.
     * </p>
     *
     * @param client           the client used to reach the DeepL API
     * @param languageRegistry the registry for validating supported languages, or null for default
     * @throws IllegalArgumentException if {@code client} is null
     */
    public DeepLPlugin(DeepLClient client, LanguageRegistry languageRegistry) {
        if (client == null) {
            throw new IllegalArgumentException("Client cannot be null");
        }
        this.client = client;
        this.languageRegistry = languageRegistry != null ? languageRegistry : new LanguageRegistry();
    }

    /**
     * Translates a single text to the target language with auto-detected source language.
     *
     * @param text       the text to translate
     * @param targetLang the target language code (e.g., "EN", "FR")
     * @return the translated text
     * @throws DeepLException           if translation fails or target language is unsupported
     * @throws IllegalArgumentException if {@code text} or {@code targetLang} is invalid
     */
    public String translate(String text, String targetLang) throws DeepLException {
        return translateText(text, targetLang, null);
    }

    /**
     * Translates a single text to the target language with auto-detected source language.
     *
     * @param text       the text to translate
     * @param targetLang the target language code (e.g., "EN", "FR")
     * @return the translated text
     * @throws DeepLException           if translation fails or target language is unsupported
     * @throws IllegalArgumentException if {@code text} or {@code targetLang} is invalid
     */
    public String translateText(String text, String targetLang) throws DeepLException {
        return translateText(text, targetLang, null);
    }

    /**
     * Translates a single text to the target language, optionally specifying the source language.
     *
     * @param text       the text to translate
     * @param targetLang the target language code (e.g., "EN", "FR")
     * @param sourceLang the source language code (e.g., "EN", "FR"), or null for auto-detection
     * @return the translated text
     * @throws DeepLException           if translation fails or languages are unsupported
     * @throws IllegalArgumentException if {@code text} or {@code targetLang} is invalid
     */
    public String translateText(String text, String targetLang, String sourceLang) throws DeepLException {
        TranslationRequest request = singleTextRequest(text, targetLang, sourceLang);
        return firstTranslation(client.translate(request));
    }

    /**
     * Translates a batch of texts to the target language, optionally specifying the source language.
     *
     * @param texts      the list of texts to translate
     * @param targetLang the target language code (e.g., "EN", "FR")
     * @param sourceLang the source language code (e.g., "EN", "FR"), or null for auto-detection
     * @return a list of translated texts in the order of input texts
     * @throws DeepLException           if translation fails or languages are invalid
     * @throws IllegalArgumentException if {@code texts} or {@code targetLang} is invalid
     */
    public List<String> translateBatch(List<String> texts, String targetLang, String sourceLang) throws DeepLException {
        TranslationRequest request = batchRequest(texts, targetLang, sourceLang);
        return allTranslations(client.translate(request), texts.size());
    }

    /**
     * Asynchronously translates a single text to the target language with auto-detected source language.
     *
     * @param text       the text to translate
     * @param targetLang the target language code (e.g., "EN", "FR")
     * @return a {@code CompletableFuture} resolving to the translated text
     * @throws DeepLException           if the target language is invalid
     * @throws IllegalArgumentException if {@code text} or {@code targetLang} is invalid
     */
    public CompletableFuture<String> translateTextAsync(String text, String targetLang) throws DeepLException {
        return translateTextAsync(text, targetLang, null);
    }

    /**
     * Asynchronously translates a single text to the target language, optionally specifying the source language.
     * <p>
     * Invalid arguments are reported immediately. A failed translation completes the future
     * exceptionally with a {@link DeepLException} as its cause.
     * </p>
     *
     * @param text       the text to translate
     * @param targetLang the target language code (e.g., "EN", "FR")
     * @param sourceLang the source language code (e.g., "FR"), or null for auto-detection
     * @return a {@code CompletableFuture} resolving to the translated text
     * @throws DeepLException           if languages are invalid
     * @throws IllegalArgumentException if {@code text} or {@code targetLang} is invalid
     */
    public CompletableFuture<String> translateTextAsync(String text, String targetLang, String sourceLang) throws DeepLException {
        TranslationRequest request = singleTextRequest(text, targetLang, sourceLang);
        return client.translateAsync(request).thenApply(completing(DeepLPlugin::firstTranslation));
    }

    /**
     * Asynchronously translates a batch of texts to the target language, optionally specifying the source language.
     * <p>
     * Invalid arguments are reported immediately. A failed translation completes the future
     * exceptionally with a {@link DeepLException} as its cause.
     * </p>
     *
     * @param texts      the list of texts to translate
     * @param targetLang the target language code (e.g., "EN", "DE")
     * @param sourceLang the source language code (e.g., "DE"), or null for auto-detection
     * @return a {@code CompletableFuture} resolving to a list of translated texts
     * @throws DeepLException           if languages are invalid
     * @throws IllegalArgumentException if {@code texts} or {@code targetLang} is invalid
     */
    public CompletableFuture<List<String>> translateBatchAsync(List<String> texts, String targetLang, String sourceLang) throws DeepLException {
        TranslationRequest request = batchRequest(texts, targetLang, sourceLang);
        int expectedCount = texts.size();
        return client.translateAsync(request).thenApply(completing(response -> allTranslations(response, expectedCount)));
    }

    private TranslationRequest singleTextRequest(String text, String targetLang, String sourceLang) throws DeepLException {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(TEXT_NOT_NULL_OR_EMPTY);
        }
        return buildRequest(List.of(text), targetLang, sourceLang);
    }

    private TranslationRequest batchRequest(List<String> texts, String targetLang, String sourceLang) throws DeepLException {
        if (texts == null || texts.isEmpty()) {
            throw new IllegalArgumentException(TEXT_BATCH_NOT_NULL_OR_EMPTY);
        }
        if (texts.size() > MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("Batch size exceeds maximum of " + MAX_BATCH_SIZE);
        }
        return buildRequest(texts, targetLang, sourceLang);
    }

    /**
     * Validates the languages and builds the request. A blank source language means auto-detection.
     */
    private TranslationRequest buildRequest(List<String> texts, String targetLang, String sourceLang) throws DeepLException {
        if (targetLang == null || targetLang.isBlank()) {
            throw new IllegalArgumentException(TARGET_LANG_NOT_NULL_OR_EMPTY);
        }
        String effectiveSourceLang = sourceLang == null || sourceLang.isBlank() ? null : sourceLang;
        validateLanguages(targetLang, effectiveSourceLang);

        TranslationRequestBuilder builder = new TranslationRequestBuilder()
                .setTargetLang(targetLang)
                .setSourceLang(effectiveSourceLang);
        texts.forEach(builder::addText);
        return builder.build();
    }

    /**
     * Validates the target and source languages using the LanguageRegistry.
     *
     * @param targetLang the target language code (e.g., "EN", "FR")
     * @param sourceLang the source language code (e.g., "FR"), or null for auto-detection
     * @throws DeepLException if languages are unsupported
     */
    private void validateLanguages(String targetLang, String sourceLang) throws DeepLException {
        if (!languageRegistry.isSupported(targetLang)) {
            throw new DeepLException("Unsupported target language: " + targetLang);
        }
        if (sourceLang != null && !languageRegistry.isSupported(sourceLang)) {
            throw new DeepLException("Unsupported source language: " + sourceLang);
        }
    }

    private static String firstTranslation(TranslationResponse response) throws DeepLException {
        List<Translation> translations = response.getTranslations();
        if (translations == null || translations.isEmpty()) {
            throw new DeepLException("No translations returned");
        }
        return translations.getFirst().getText();
    }

    private static List<String> allTranslations(TranslationResponse response, int expectedCount) throws DeepLException {
        List<Translation> translations = response.getTranslations() == null ? List.of() : response.getTranslations();
        if (translations.size() != expectedCount) {
            throw new DeepLException("Invalid translation count: expected " + expectedCount + ", got " + translations.size());
        }
        return translations.stream().map(Translation::getText).toList();
    }

    /**
     * Adapts a response mapper for use in a {@link CompletableFuture} stage, so that a
     * {@link DeepLException} completes the stage exceptionally.
     */
    private static <T> Function<TranslationResponse, T> completing(ResponseMapper<T> mapper) {
        return response -> {
            try {
                return mapper.map(response);
            } catch (DeepLException e) {
                throw new CompletionException(e);
            }
        };
    }

    /**
     * Retrieves the underlying DeepL client instance.
     *
     * @return the DeepLClient instance
     */
    public DeepLClient getClient() {
        return client;
    }

    /**
     * Retrieves all cache entries from the translation cache, if available.
     *
     * @return a list of cache entries, or an empty list if no cache is available
     */
    public List<TranslationCache.CacheEntry> getAllCache() {
        TranslationCache cache = cache();
        return cache != null ? cache.getAllCache() : List.of();
    }

    /**
     * Retrieves monitoring statistics for the DeepL client, if available.
     *
     * @return monitoring statistics, or null if the client does not provide them
     */
    public DeepLClientImpl.MonitoringStats getMonitoringStats() {
        return client instanceof DeepLClientImpl impl ? impl.getMonitoringStats() : null;
    }

    /**
     * Shuts down all resources associated with the DeepL client.
     */
    public void shutdown() {
        client.close();
    }

    /**
     * Shuts down all resources associated with the DeepL client. Equivalent to {@link #shutdown()}.
     */
    @Override
    public void close() {
        shutdown();
    }

    /**
     * Clears the translation cache, if available.
     */
    public void clearCache() {
        TranslationCache cache = cache();
        if (cache != null) {
            cache.clear();
        }
    }

    private TranslationCache cache() {
        return client instanceof DeepLClientImpl impl ? impl.getCache() : null;
    }

    /**
     * Maps a translation response to a result, failing with {@link DeepLException} when it is unusable.
     *
     * @param <T> the result type
     */
    @FunctionalInterface
    private interface ResponseMapper<T> {
        T map(TranslationResponse response) throws DeepLException;
    }
}
