# DeepL API Java Library

## Overview

This Java library provides a high-performance, robust interface for interacting with the [DeepL translation API](https://www.deepl.com/pro-api). It supports synchronous and asynchronous translations, batch processing, language validation, caching with persistent storage, rate limiting, retry mechanisms with exponential backoff, a circuit breaker pattern, and detailed monitoring. Designed for scalability, reliability, and ease of use, it is ideal for applications requiring efficient text translations (JDK21).

The library is organized into modular packages, each handling specific functionalities:

- `com.java.vidigal.code`: Core plugin and main entry point.
- `com.java.vidigal.code.builder`: Fluent builder for creating translation requests.
- `com.java.vidigal.code.client`: Client interface and implementation for API communication.
- `com.java.vidigal.code.exception`: Custom exception classes for clear error handling.
- `com.java.vidigal.code.language`: Language management and validation.
- `com.java.vidigal.code.request`: Data models for translation requests and responses.
- `com.java.vidigal.code.utilities.cache`: Thread-safe caching with LRU eviction and persistent storage.
- `com.java.vidigal.code.utilities.config`: Flexible configuration management.
- `com.java.vidigal.code.utilities.ratelimit`: Token bucket-based rate limiting.
- `com.java.vidigal.code.test`: Comprehensive unit and integration tests.

## Key Features

- **Synchronous and Asynchronous Translations**: Supports blocking and non-blocking operations using `CompletableFuture` with virtual threads for superior concurrency.
- **Batch Processing**: Translates multiple texts in a single API call for maximum efficiency.
- **Language Validation**: Validates source and target languages against a dynamic registry that can be updated from the DeepL API.
- **High-Performance Caching**: Thread-safe cache with configurable TTL, highly efficient **O(1) LRU eviction**, and optional persistent storage using JSON.
- **Rate Limiting**: A robust token bucket algorithm to enforce API request limits and prevent `429` errors.
- **Retry Mechanism**: Automatic retries for transient errors (HTTP 429, 500, 502, 503, 504 and network failures) with configurable exponential backoff, for both synchronous and asynchronous calls.
- **Circuit Breaker**: Protects your application from repeated failures by temporarily halting requests to an unhealthy API.
- **Detailed Monitoring**: Tracks request success/failure counts, average latency, cache hits/misses, and error types for operational insights.
- **Graceful Resource Management**: Ensures proper cleanup of HTTP connections, thread pools, and cache cleanup threads via `shutdown()` or try-with-resources (`DeepLPlugin` is `AutoCloseable`).
- **Flexible Configuration**: Extensive options for timeouts, retries, caching, and rate limiting, configurable via a fluent builder or external properties.
- **Clear Exception Handling**: A modular exception hierarchy with `DeepLException` and `DeepLApiException` for client and API errors.
- **Comprehensive Documentation**: Javadoc for all public methods in `DeepLPlugin` to enhance IDE usability and developer experience.

## Components

### DeepLPlugin

- **Purpose**: The main entry point and facade for interacting with the DeepL API.
- **Key Methods**:
  - `translateText(String text, String targetLang)`: Translates a single text synchronously.
  - `translateTextAsync(String text, String targetLang)`: Translates a single text asynchronously.
  - `translateBatch(List<String> texts, String targetLang, String sourceLang)`: Translates a batch of texts synchronously.
  - `translateBatchAsync(List<String> texts, String targetLang, String sourceLang)`: Translates a batch of texts asynchronously.
  - `shutdown()` / `close()`: Closes all underlying resources (HTTP client, thread pools, cache cleanup threads).
  - **Javadoc**: Fully documented for developer convenience.

### DeepLClient and DeepLClientImpl

- **Purpose**: Manages all HTTP communication with the DeepL API.
- **Features**:
  - Uses `java.net.http.HttpClient` with HTTP/2 support.
  - Orchestrates retry logic, rate limiting, the circuit breaker, and caching.
  - Provides detailed monitoring statistics (success/failure counts, latency, cache hit ratio).

### LanguageRegistry

- **Purpose**: Manages and validates language codes.
- **Features**:
  - Pre-populated with common languages from the `Language` enum.
  - Supports dynamic fetching of supported languages directly from the DeepL API.
  - Allows adding/removing custom languages and resetting to defaults.

### TranslationRequestBuilder

- **Purpose**: Constructs `TranslationRequest` objects safely.
- **Features**:
  - Fluent API for setting texts and source/target languages.
  - Validates inputs to prevent invalid requests before they are sent.

### TranslationCache

- **Purpose**: Caches translation results to reduce API calls, latency, and costs.
- **Features**:
  - Thread-safe with configurable TTL and highly efficient **O(1) LRU eviction**, backed by a `LinkedHashMap`.
  - Optional persistent storage to disk using JSON serialization.
  - Tracks cache hits and misses for monitoring purposes.

### DeepLConfig and DeepLConfigBuilder

- **Purpose**: Manages all client configuration settings.
- **Features**:
  - Configurable API URL, auth key, timeouts, retries, rate limits, caching, and persistent storage.
  - Fluent builder pattern with strict input validation.
  - Supports loading configuration from system properties or environment variables.

### TokenBucketRateLimiter

- **Purpose**: Controls the rate of API requests to respect usage limits.
- **Features**:
  - A thread-safe, high-performance token bucket algorithm.
  - Configurable bucket capacity (requests per second) and cooldown period.

### Exception Handling

- **DeepLException**: Base exception for translation failures (e.g., network errors, interruptions, unsupported languages, an open circuit breaker). It is the only checked exception thrown by the translation methods; asynchronous methods complete exceptionally with it as the cause.
- **DeepLApiException**: Handles API-specific errors and includes the HTTP status code.
- **Package**: `com.java.vidigal.code.exception` for modularity.

## Setup

### Prerequisites

- **Java Version**: **Java 21 or later** (due to the use of virtual threads and other modern features).
- **Dependencies**:
  - Jackson (`com.fasterxml.jackson.core`) for JSON processing.
  - SLF4J (`org.slf4j`) for logging.
  - JUnit and Mockito for testing.

### Maven Dependencies

The library is published on Maven Central. Add it to your `pom.xml`:

```xml
<dependency>
  <groupId>io.github.vidigal-code</groupId>
  <artifactId>deepl-api-java</artifactId>
  <version>1.0.1</version>
</dependency>
```

Jackson and the SLF4J API come in transitively. The library ships no logging backend or
configuration: add the SLF4J binding of your choice (Logback, Log4j 2, `slf4j-simple`, ...) to see its logs.

### DeepL API Key

Obtain an API key from [DeepL](https://www.deepl.com/pro-api). The library supports both free and pro API endpoints:

- **Free API**: `https://api-free.deepl.com/v2/translate`
- **Pro API**: `https://api.deepl.com/v2/translate`

## Usage

### Basic Translation

```java
// Keep the key out of your source code, e.g. in an environment variable.
String authKey = System.getenv("DEEPL_AUTH_KEY");

// try-with-resources calls shutdown() for you.
try (DeepLPlugin plugin = new DeepLPlugin("https://api-free.deepl.com/v2/translate", authKey)) {
    String result = plugin.translateText("Hello, world!", "FR");
    System.out.println(result); // Output: Bonjour, le monde !
} catch (DeepLException e) {
    e.printStackTrace();
}
```

### Asynchronous Translation

```java
try (DeepLPlugin plugin = new DeepLPlugin("https://api-free.deepl.com/v2/translate", authKey)) {
    plugin.translateTextAsync("Hello, world!", "FR")
        .thenAccept(result -> System.out.println(result)) // Output: Bonjour, le monde !
        .join(); // Wait for the async task to complete
} catch (DeepLException e) {
    e.printStackTrace(); // invalid arguments or unsupported language
}
```

### Batch Translation

```java
try (DeepLPlugin plugin = new DeepLPlugin("https://api-free.deepl.com/v2/translate", authKey)) {
    List<String> texts = List.of("Hello", "World");
    List<String> results = plugin.translateBatch(texts, "ES", "EN");
    System.out.println(results); // Output: [Hola, Mundo]
} catch (DeepLException e) {
    e.printStackTrace();
}
```

### Custom Configuration with Persistent Cache

```java
DeepLConfig config = DeepLConfig.builder()
    .apiUrl("https://api.deepl.com/v2/translate")
    .authKey(System.getenv("DEEPL_AUTH_KEY"))
    .connectionTimeout(5000)
    .socketTimeout(10000)
    .maxRequestsPerSecond(10)
    .maxRetries(3)
    .enableRetry(true)
    .enableCache(true)
    .enablePersistentCache(true, "/path/to/your/cache.json")
    .cacheTtlMillis(3_600_000) // 1 hour
    .build();

DeepLPlugin plugin = new DeepLPlugin(config);
// ... use the plugin ...
plugin.shutdown();
```

### Configuration via Properties/Environment Variables

Load configuration automatically from system properties or environment variables.

```java
// Requires DEEPL_API_URL and DEEPL_AUTH_KEY to be set
DeepLConfig config = DeepLConfig.fromProperties();
DeepLPlugin plugin = new DeepLPlugin(config);
// ... use the plugin ...
plugin.shutdown();
```

Example environment variables:

```bash
export DEEPL_API_URL="https://api.deepl.com/v2/translate"
export DEEPL_AUTH_KEY="YOUR_API_KEY:fx"
export DEEPL_CACHE_ENABLED="true"
export DEEPL_PERSISTENT_CACHE_ENABLED="true"
export DEEPL_PERSISTENT_CACHE_PATH="/var/data/deepl_cache.json"
```

System properties use the prefix `deepl.` (e.g., `deepl.api.url`). Environment variables use uppercase with underscores (e.g., `DEEPL_API_URL`).

## Testing

The library includes a comprehensive test suite under `src/test/java/com/java/vidigal/code/test`.

### Running Tests

- **Tests** (no network or API key required; the HTTP transport is replaced by a test double):
  ```bash
  mvn test
  ```

- **Tests with coverage report** (written to `target/site/jacoco/index.html`):
  ```bash
  mvn verify
  ```

- **Static analysis** against a SonarQube server (token read from the `SONAR_TOKEN` environment variable):
  ```bash
  mvn verify sonar:sonar -Dsonar.host.url=http://localhost:9000 -Dsonar.projectKey=deepl-api-java
  ```

- **Live example**: `DeepLPluginExample` calls the real API using the `DEEPL_AUTH_KEY` environment variable.

## Releasing

Releases are automated by the [`Release`](.github/workflows/release.yml) workflow:

1. Set the new version in `pom.xml` (and in the dependency snippet above) and push to `main`.
2. Push a matching tag: `git tag v1.2.3 && git push origin v1.2.3`.

The workflow runs the tests, signs the artifacts, publishes them to Maven Central and creates the
GitHub release. It needs the repository secrets `CENTRAL_USERNAME`, `CENTRAL_PASSWORD` (a Central
Portal user token) and `GPG_PRIVATE_KEY`.

## Configuration Options

| Option                  | Description                                            | Default                |
|-------------------------|--------------------------------------------------------|------------------------|
| `apiUrl`                | DeepL API endpoint URL (absolute http/https URL)       | None (required)        |
| `authKey`               | API authentication key                                 | None (required)        |
| `connectionTimeout`     | HTTP connection timeout (ms)                           | 5000                   |
| `socketTimeout`         | HTTP socket timeout (ms)                               | 10000                  |
| `maxRequestsPerSecond`  | Maximum API requests per second for rate limiting      | 10                     |
| `maxRetries`            | Maximum retry attempts for transient errors            | 3                      |
| `retryStrategy`         | Delay between retries (any `RetryStrategy`)            | Exponential, 1s to 30s |
| `rateLimitCooldown`     | Rate limiter cooldown period (ms)                      | 5000                   |
| `enableRetry`           | Enable/disable retries for transient errors            | true                   |
| `closedThreadAuto`      | To enable auto-closure                                 | false                  |
| `enableCache`           | Enable/disable in-memory caching                       | false                  |
| `enablePersistentCache` | Enable/disable persistent cache storage                | false                  |
| `persistentCachePath`   | File path for persistent cache                         | None (if enabled)      |
| `cacheTtlMillis`        | Cache entry Time-To-Live (ms)                          | 3,600,000 (1 hour)     |
| `cleanupIntervalMillis` | Cache cleanup interval (ms)                            | 1,800,000 (30 mins)    |
| `trackInstances`        | Auto-shutdown via JVM hook                             | false                  |

**Warning**: Use `trackInstances` with caution in managed environments (e.g., Spring Boot, Jakarta EE), as it may conflict with the container's lifecycle. Prefer manual `plugin.shutdown()` in such cases.

## Monitoring and Statistics

Access detailed metrics for operational insight:

```java
DeepLClientImpl.MonitoringStats stats = plugin.getMonitoringStats();
if (stats != null) {
    System.out.println("Success Count: " + stats.successCount());
    System.out.println("Failure Count: " + stats.failureCount());
    System.out.println("Average Latency: " + stats.averageLatencyMillis() + "ms");
    if (stats.cacheStats() != null) {
        System.out.println("Cache Hit Ratio: " + stats.cacheStats().cacheHitRatio());
    }
}
```

## Notes

- **Shutdown**: **Always call `plugin.shutdown()`** (or use try-with-resources) to release resources like thread pools and prevent memory leaks, especially in long-running applications.
- **Cache**: `clearCache()` empties the cache but keeps it working; its cleanup thread is stopped by `shutdown()`.
- **Logging**: The library logs through the SLF4J API and ships no logging configuration, so it never overrides your application's setup.
- **Virtual Threads**: The use of Java 21 virtual threads makes this library highly scalable for I/O-bound tasks like API calls.
- **Persistent Cache**: JSON is used for human readability. For extreme performance scenarios, the cache implementation can be extended to support binary formats like Protocol Buffers.

## Contributing

Contributions are welcome! Please submit issues or pull requests to the project repository. Ensure your code follows the existing style, includes tests, and updates documentation as needed.

## License

This library is licensed under the MIT License.
See the [LICENSE](https://github.com/Vidigal-code/deepl-api-java/blob/main/License.mit) file for more details.

---

## Credits

- **Creator**: Kauan Vidigal
- **Translation API**: [DeepL](https://www.deepl.com/)
- **Contributions**: Contributions are welcome! Feel free to fork the repository, open an issue, or submit a pull
  request for improvements or new features.

## Links

- [DeepL API Documentation](https://www.deepl.com/docs-api)
- [DeepL API GitHub](https://github.com/DeepLcom/deepl-java)
