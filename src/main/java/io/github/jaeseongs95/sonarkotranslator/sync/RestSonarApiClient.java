package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import io.github.jaeseongs95.sonarkotranslator.service.BoundedByteStreams;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class RestSonarApiClient implements SonarApiClient {

    public static final int DEFAULT_MAX_RESPONSE_BYTES = 32 * 1024 * 1024;
    static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
    static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(30);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final int maxResponseBytes;

    @Autowired
    public RestSonarApiClient(
            L10nAppProperties props,
            ObjectMapper objectMapper,
            ObjectProvider<RestClient.Builder> builderProvider
    ) {
        this(
                props,
                objectMapper,
                builderProvider,
                DEFAULT_MAX_RESPONSE_BYTES,
                DEFAULT_CONNECT_TIMEOUT,
                DEFAULT_READ_TIMEOUT
        );
    }

    RestSonarApiClient(
            L10nAppProperties props,
            ObjectMapper objectMapper,
            ObjectProvider<RestClient.Builder> builderProvider,
            int maxResponseBytes,
            Duration connectTimeout,
            Duration readTimeout
    ) {
        this(
                props,
                objectMapper,
                builderProvider,
                createTimeoutRequestFactory(connectTimeout, readTimeout),
                maxResponseBytes
        );
    }

    RestSonarApiClient(
            L10nAppProperties props,
            ObjectMapper objectMapper,
            ObjectProvider<RestClient.Builder> builderProvider,
            ClientHttpRequestFactory requestFactory,
            int maxResponseBytes
    ) {
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("maxResponseBytes must be positive: " + maxResponseBytes);
        }
        if (requestFactory == null) {
            throw new IllegalArgumentException("requestFactory must not be null");
        }
        this.objectMapper = objectMapper;
        this.maxResponseBytes = maxResponseBytes;
        RestClient.Builder provided = builderProvider == null ? null : builderProvider.getIfAvailable();
        RestClient.Builder builder = provided != null ? provided.clone() : RestClient.builder();
        this.restClient = builder
                .requestFactory(requestFactory)
                .baseUrl(props.getApiUrl())
                .build();
    }

    static JdkClientHttpRequestFactory createTimeoutRequestFactory(Duration connectTimeout, Duration readTimeout) {
        if (connectTimeout == null || connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("connectTimeout must be positive: " + connectTimeout);
        }
        if (readTimeout == null || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("readTimeout must be positive: " + readTimeout);
        }
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout);
        return factory;
    }

    @Override
    public String fetchVersion() {
        JsonNode root = fetchBoundedJson("/api/system/status");
        return root.path("version").asString("unknown");
    }

    @Override
    public Map<String, String> fetchKoMessages() {
        JsonNode msgs = fetchBoundedJson("/api/l10n/index?locale=ko").path("messages");
        Map<String, String> out = new HashMap<>();
        for (var entry : msgs.properties()) {
            out.put(entry.getKey(), entry.getValue().asString(""));
        }
        return out;
    }

    private JsonNode fetchBoundedJson(String uri) {
        AtomicReference<IOException> ceilingViolation = new AtomicReference<>();
        try {
            return restClient.get()
                    .uri(uri)
                    .exchange((_request, response) -> parseBoundedResponse(uri, response, ceilingViolation));
        } catch (UncheckedIOException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            IOException over = ceilingViolation.get();
            if (over != null) {
                UncheckedIOException wrapped = new UncheckedIOException(over);
                wrapped.addSuppressed(ex);
                throw wrapped;
            }
            throw ex;
        }
    }

    private JsonNode parseBoundedResponse(
            String uri,
            ClientHttpResponse response,
            AtomicReference<IOException> ceilingViolation
    ) {
        try {
            HttpStatusCode status = response.getStatusCode();
            if (!status.is2xxSuccessful()) {
                throw new IllegalStateException(
                        "SonarQube API request failed (" + uri + "): HTTP " + status.value());
            }
            if (status.value() == HttpStatus.NO_CONTENT.value()) {
                throw new IllegalStateException(
                        "SonarQube API returned empty response (" + uri + "): HTTP " + status.value());
            }
            long contentLength = response.getHeaders().getContentLength();
            if (contentLength > maxResponseBytes) {
                IOException over = new IOException(
                        "SonarQube API response Content-Length (" + contentLength
                                + ") exceeds maximum allowed bytes: " + maxResponseBytes);
                ceilingViolation.set(over);
                throw new UncheckedIOException(over);
            }
            byte[] bodyBytes = BoundedByteStreams.readAllBounded(
                    response.getBody(),
                    maxResponseBytes,
                    "SonarQube API response"
            );
            String bodyText = new String(bodyBytes, resolveCharset(response.getHeaders().getContentType()));
            if (bodyText.isBlank()) {
                throw new IllegalStateException(
                        "SonarQube API returned empty response (" + uri + "): HTTP " + status.value());
            }
            return objectMapper.readTree(bodyText);
        } catch (IOException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("exceeds maximum allowed bytes")) {
                ceilingViolation.set(ex);
            }
            throw new UncheckedIOException(ex);
        } finally {
            closeBodyQuietly(response);
        }
    }

    private static void closeBodyQuietly(ClientHttpResponse response) {
        try {
            InputStream body = response.getBody();
            if (body != null) {
                body.close();
            }
        } catch (IOException ignored) {
            // Best-effort abort so ClientHttpResponse.close() cannot drain an oversized or error body
        }
    }

    private static Charset resolveCharset(MediaType contentType) {
        return contentType != null && contentType.getCharset() != null
                ? contentType.getCharset()
                : StandardCharsets.UTF_8;
    }
}
