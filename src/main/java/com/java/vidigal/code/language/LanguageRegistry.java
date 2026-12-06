package com.java.vidigal.code.language;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A thread-safe registry for managing supported DeepL translation languages.
 * Can be initialized with default languages and updated dynamically via the DeepL API.
 * <p>
 * This class supports dependency injection for improved testability and flexibility.
 * </p>
 *
 * @author Vidigal
 */
public class LanguageRegistry {

    private static final Logger logger = LoggerFactory.getLogger(LanguageRegistry.class);
    private static final int HTTP_OK = 200;
    private static final String LANGUAGES_RESOURCE = "languages";
    private static final String TARGET_LANGUAGES_QUERY = "type=target";
    private static final String AUTH_SCHEME = "DeepL-Auth-Key ";
    private static final String LANGUAGE_CODE_FIELD = "language";
    private static final TypeReference<List<Map<String, Object>>> LANGUAGES_TYPE = new TypeReference<>() {
    };

    private final Set<String> supportedLanguages = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean hasFetchedFromApi = new AtomicBoolean(false);
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    /**
     * Constructs a new LanguageRegistry with a default HTTP client and object mapper.
     * This constructor is primarily used in production environments.
     */
    public LanguageRegistry() {
        this(HttpClient.newHttpClient(), new ObjectMapper());
    }

    /**
     * Constructs a new LanguageRegistry with provided dependencies.
     * This constructor enables dependency injection for better testability.
     *
     * @param httpClient   the HTTP client for API requests
     * @param objectMapper the object mapper for JSON serialization/deserialization
     */
    public LanguageRegistry(HttpClient httpClient, ObjectMapper objectMapper) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        resetToDefaults();
    }

    /**
     * Factory method to create a LanguageRegistry with a custom HttpClient.
     * Useful for configuring specific HTTP client settings.
     *
     * @param httpClient the custom HTTP client
     * @return a new LanguageRegistry instance
     */
    public static LanguageRegistry withHttpClient(HttpClient httpClient) {
        return new LanguageRegistry(httpClient, new ObjectMapper());
    }

    /**
     * Factory method to create a LanguageRegistry with a custom ObjectMapper.
     * Useful for specific JSON processing configurations.
     *
     * @param objectMapper the custom object mapper
     * @return a new LanguageRegistry instance
     */
    public static LanguageRegistry withObjectMapper(ObjectMapper objectMapper) {
        return new LanguageRegistry(HttpClient.newHttpClient(), objectMapper);
    }

    /**
     * Asynchronously fetches supported languages from the DeepL API.
     * Only fetches once unless reset. A failed fetch completes with {@code false} and may be retried.
     *
     * @param apiUrl  the DeepL API base URL (e.g., "https://api.deepl.com/v2")
     * @param authKey the DeepL authentication key
     * @return a CompletableFuture indicating success (true) or failure (false)
     * @throws IllegalArgumentException if {@code apiUrl} or {@code authKey} is null or blank,
     *                                  or {@code apiUrl} is not a valid HTTP(S) URL
     */
    public CompletableFuture<Boolean> fetchFromApi(String apiUrl, String authKey) {
        if (apiUrl == null || apiUrl.isBlank()) {
            throw new IllegalArgumentException("API URL cannot be null or blank");
        }
        if (authKey == null || authKey.isBlank()) {
            throw new IllegalArgumentException("Authentication key cannot be null or blank");
        }

        HttpRequest request = HttpRequest.newBuilder()
                .uri(languagesUri(apiUrl))
                .header("Authorization", AUTH_SCHEME + authKey)
                .GET()
                .build();

        if (hasFetchedFromApi.getAndSet(true)) {
            logger.debug("Languages already fetched from API, skipping");
            return CompletableFuture.completedFuture(true);
        }

        return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(this::registerLanguages)
                .exceptionally(throwable -> {
                    logger.error("Failed to fetch languages from API", throwable);
                    return false;
                })
                .thenApply(fetched -> {
                    if (Boolean.FALSE.equals(fetched)) {
                        hasFetchedFromApi.set(false);
                    }
                    return fetched;
                });
    }

    private static URI languagesUri(String apiUrl) {
        String baseUrl = apiUrl.endsWith("/") ? apiUrl : apiUrl + '/';
        return URI.create(baseUrl + LANGUAGES_RESOURCE + '?' + TARGET_LANGUAGES_QUERY);
    }

    /**
     * Adds the languages contained in a successful API response to the supported set.
     *
     * @param response the HTTP response of the languages endpoint
     * @return true if the response was successful and its languages were registered
     * @throws UncheckedIOException if the response body is not the expected JSON
     */
    private boolean registerLanguages(HttpResponse<String> response) {
        if (response.statusCode() != HTTP_OK) {
            logger.error("Failed to fetch languages, status: {}", response.statusCode());
            return false;
        }
        List<Map<String, Object>> languages;
        try {
            languages = objectMapper.readValue(response.body(), LANGUAGES_TYPE);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
        Set<String> apiLanguages = languages.stream()
                .map(language -> language.get(LANGUAGE_CODE_FIELD))
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .filter(code -> !code.isBlank())
                .map(LanguageRegistry::normalize)
                .collect(Collectors.toSet());
        supportedLanguages.addAll(apiLanguages);
        logger.info("Successfully fetched {} languages from API", apiLanguages.size());
        return true;
    }

    /**
     * Checks if a language code is supported (case-insensitive).
     *
     * @param code the language code (e.g., "EN", "FR")
     * @return true if supported, false otherwise
     */
    public boolean isSupported(String code) {
        if (code == null || code.isBlank()) {
            return false;
        }
        return supportedLanguages.contains(normalize(code));
    }

    /**
     * Adds a custom language code to the supported set.
     *
     * @param code the language code to add
     */
    public void addLanguage(String code) {
        if (code != null && !code.isBlank()) {
            supportedLanguages.add(normalize(code));
            logger.debug("Added custom language: {}", code);
        }
    }

    /**
     * Removes a language code from the supported set.
     *
     * @param code the language code to remove
     */
    public void removeLanguage(String code) {
        if (code != null && !code.isBlank()) {
            supportedLanguages.remove(normalize(code));
            logger.debug("Removed language: {}", code);
        }
    }

    /**
     * Resets supported languages to defaults from {@link Language}.
     */
    public void resetToDefaults() {
        supportedLanguages.clear();
        Set<String> defaultCodes = Stream.of(Language.values())
                .map(lang -> normalize(lang.getCode()))
                .collect(Collectors.toSet());
        supportedLanguages.addAll(defaultCodes);
        hasFetchedFromApi.set(false);
        logger.debug("Reset to default languages: {} languages loaded", defaultCodes.size());
    }

    private static String normalize(String code) {
        return code.toLowerCase(Locale.ROOT);
    }

    /**
     * Returns an unmodifiable view of supported language codes.
     *
     * @return an unmodifiable set of language codes
     */
    public Set<String> getAllSupportedLanguages() {
        return Collections.unmodifiableSet(supportedLanguages);
    }

    /**
     * Returns the number of currently supported languages.
     *
     * @return the count of supported languages
     */
    public int getSupportedLanguageCount() {
        return supportedLanguages.size();
    }

    /**
     * Checks if the registry has fetched languages from the API.
     *
     * @return true if an API fetch has been attempted, false otherwise
     */
    public boolean hasFetchedFromApi() {
        return hasFetchedFromApi.get();
    }

    /**
     * Resets the API fetch flag, allowing a new fetch to be performed.
     * This method is primarily intended for testing purposes.
     */
    public void resetApiFetchFlag() {
        hasFetchedFromApi.set(false);
        logger.debug("API fetch flag reset");
    }
}