package com.java.vidigal.code.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.java.vidigal.code.DeepLPlugin;
import com.java.vidigal.code.exception.DeepLApiException;
import com.java.vidigal.code.exception.DeepLException;
import com.java.vidigal.code.language.LanguageRegistry;
import com.java.vidigal.code.utilities.config.DeepLConfig;
import com.java.vidigal.code.utilities.config.DeepLConfigBuilder;
import com.java.vidigal.code.utilities.config.ExponentialBackoffStrategy;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end tests that drive {@link DeepLPlugin} with its real HTTP client against a local
 * server standing in for the DeepL API. Nothing inside the library is replaced by a test double.
 */
class DeepLPluginIntegrationTest {

    private static final String AUTH_KEY = "integration-key";
    private static final String TRANSLATE_PATH = "/v2/translate";
    private static final String LANGUAGES_PATH = "/v2/languages";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<ReceivedRequest> received = new CopyOnWriteArrayList<>();
    private final Queue<Integer> forcedStatuses = new ConcurrentLinkedQueue<>();
    private HttpServer server;

    /**
     * A request as seen by the fake API.
     */
    private record ReceivedRequest(String method, String path, String query, String authorization,
                                   String contentType, String body) {
    }

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext(TRANSLATE_PATH, this::handleTranslate);
        server.createContext(LANGUAGES_PATH, exchange -> {
            capture(exchange);
            respond(exchange, 200, "[{\"language\":\"BG\",\"name\":\"Bulgarian\"},{\"language\":\"ET\",\"name\":\"Estonian\"}]");
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    /**
     * Answers like the DeepL API: every text is "translated" to {@code <text>-<target_lang>}.
     */
    private void handleTranslate(HttpExchange exchange) throws IOException {
        JsonNode request = objectMapper.readTree(capture(exchange).body());
        Integer forcedStatus = forcedStatuses.poll();
        if (forcedStatus != null) {
            respond(exchange, forcedStatus, "{\"message\":\"forced failure\"}");
            return;
        }
        List<String> translations = new ArrayList<>();
        for (JsonNode text : request.get("text")) {
            translations.add("{\"detected_source_language\":\"EN\",\"text\":\""
                    + text.asText() + "-" + request.get("target_lang").asText() + "\"}");
        }
        respond(exchange, 200, "{\"translations\":[" + String.join(",", translations) + "]}");
    }

    private ReceivedRequest capture(HttpExchange exchange) throws IOException {
        ReceivedRequest request = new ReceivedRequest(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getPath(),
                exchange.getRequestURI().getQuery(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        received.add(request);
        return request;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (exchange) {
            exchange.getResponseBody().write(bytes);
        }
    }

    private String baseUrl() {
        return "http://" + server.getAddress().getHostString() + ":" + server.getAddress().getPort() + "/v2";
    }

    private DeepLConfigBuilder configBuilder() {
        return DeepLConfig.builder()
                .apiUrl(baseUrl() + "/translate")
                .authKey(AUTH_KEY)
                .maxRequestsPerSecond(100)
                .retryStrategy(new ExponentialBackoffStrategy(1, 2.0, 5));
    }

    @Test
    void shouldTranslateTextOverHttp() throws Exception {
        try (DeepLPlugin plugin = new DeepLPlugin(configBuilder().build())) {
            assertEquals("Olá, mundo çã ✓-PT", plugin.translateText("Olá, mundo çã ✓", "PT", "en"));
        }

        ReceivedRequest request = received.getFirst();
        assertEquals("POST", request.method());
        assertEquals(TRANSLATE_PATH, request.path());
        assertEquals("DeepL-Auth-Key " + AUTH_KEY, request.authorization());
        assertEquals("application/json", request.contentType());
        JsonNode body = objectMapper.readTree(request.body());
        assertEquals("Olá, mundo çã ✓", body.get("text").get(0).asText(), "Text must travel as UTF-8");
        assertEquals("PT", body.get("target_lang").asText());
        assertEquals("en", body.get("source_lang").asText());
        assertEquals(3, body.size(), "Only the DeepL fields are sent");
    }

    @Test
    void shouldTranslateBatchSynchronouslyAndAsynchronously() throws Exception {
        try (DeepLPlugin plugin = new DeepLPlugin(configBuilder().build())) {
            assertEquals(List.of("Hello-ES", "World-ES"), plugin.translateBatch(List.of("Hello", "World"), "ES", null));
            assertEquals(List.of("Hello-FR", "World-FR"),
                    plugin.translateBatchAsync(List.of("Hello", "World"), "FR", null).get());
            assertEquals("Hi-DE", plugin.translateTextAsync("Hi", "DE").get());
        }

        assertEquals(3, received.size());
        assertFalse(objectMapper.readTree(received.getFirst().body()).has("source_lang"),
                "An auto-detected source language is omitted from the request");
    }

    @Test
    void shouldRetryTransientFailuresAndReportStats() throws Exception {
        forcedStatuses.addAll(List.of(429, 503));

        try (DeepLPlugin plugin = new DeepLPlugin(configBuilder().maxRetries(2).build())) {
            assertEquals("Hello-ES", plugin.translateText("Hello", "ES"));

            assertEquals(3, received.size(), "Two failed attempts and the successful one");
            assertEquals(1, plugin.getMonitoringStats().successCount());
            assertEquals(0, plugin.getMonitoringStats().failureCount());
            assertEquals(1L, plugin.getMonitoringStats().errorTypeCounts().get("HTTP_429"));
            assertEquals(1L, plugin.getMonitoringStats().errorTypeCounts().get("HTTP_503"));
        }
    }

    @Test
    void shouldSurfaceApiErrorsWithTheirStatus() {
        forcedStatuses.addAll(List.of(403, 456));

        try (DeepLPlugin plugin = new DeepLPlugin(configBuilder().build())) {
            DeepLApiException sync = assertThrows(DeepLApiException.class, () -> plugin.translateText("Hello", "ES"));
            assertEquals(403, sync.getStatusCode());

            ExecutionException async = assertThrows(ExecutionException.class,
                    () -> plugin.translateTextAsync("Hello", "ES").get());
            assertEquals(456, assertInstanceOf(DeepLApiException.class, async.getCause()).getStatusCode());

            assertEquals(2, received.size(), "Client errors are not retried");
            assertEquals(2, plugin.getMonitoringStats().failureCount());
        }
    }

    @Test
    void shouldServeRepeatedTranslationsFromCacheUntilCleared() throws Exception {
        try (DeepLPlugin plugin = new DeepLPlugin(configBuilder().enableCache(true).build())) {
            plugin.translateText("Hello", "ES");
            plugin.translateText("Hello", "ES");
            plugin.translateTextAsync("Hello", "ES").get();
            assertEquals(1, received.size(), "Identical requests hit the API once");
            assertEquals(1, plugin.getAllCache().size());
            assertEquals(2, plugin.getMonitoringStats().cacheStats().cacheHits());

            plugin.translateText("Hello", "FR");
            assertEquals(2, received.size(), "A different target language is a different request");

            plugin.clearCache();
            plugin.translateText("Hello", "ES");
            assertEquals(3, received.size(), "A cleared cache asks the API again");
        }
    }

    @Test
    void shouldReusePersistentCacheAcrossInstances(@TempDir Path directory) throws Exception {
        Path cacheFile = directory.resolve("nested").resolve("cache.json");
        DeepLConfig config = configBuilder().enableCache(true).enablePersistentCache(true, cacheFile.toString()).build();

        try (DeepLPlugin first = new DeepLPlugin(config)) {
            assertEquals("Hello-ES", first.translateText("Hello", "ES"));
        }
        assertTrue(Files.exists(cacheFile), "The cache file is written, creating missing directories");

        try (DeepLPlugin second = new DeepLPlugin(config)) {
            assertEquals("Hello-ES", second.translateText("Hello", "ES"));
            assertEquals(1, received.size(), "The second instance answers from the persisted cache");

            second.clearCache();
            assertFalse(Files.exists(cacheFile), "Clearing the cache deletes its file");
        }
    }

    @Test
    void shouldFetchSupportedLanguagesAndThenAcceptThem() throws Exception {
        LanguageRegistry registry = new LanguageRegistry();
        try (DeepLPlugin plugin = new DeepLPlugin(configBuilder().build(), registry)) {
            assertThrows(DeepLException.class, () -> plugin.translateText("Hello", "BG"), "BG is not a default language");

            assertTrue(registry.fetchFromApi(baseUrl(), AUTH_KEY).get());

            assertEquals("Hello-BG", plugin.translateText("Hello", "BG"));
        }

        ReceivedRequest languagesRequest = received.getFirst();
        assertEquals("GET", languagesRequest.method());
        assertEquals(LANGUAGES_PATH, languagesRequest.path());
        assertEquals("type=target", languagesRequest.query());
        assertEquals("DeepL-Auth-Key " + AUTH_KEY, languagesRequest.authorization());
    }
}
