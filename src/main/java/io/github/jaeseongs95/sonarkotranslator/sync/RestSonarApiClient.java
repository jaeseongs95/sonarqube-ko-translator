package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import io.github.jaeseongs95.sonarkotranslator.service.BoundedByteStreams;
import java.io.IOException;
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
import org.springframework.http.MediaType;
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
        this(props, objectMapper, builderProvider, DEFAULT_MAX_RESPONSE_BYTES);
    }

    RestSonarApiClient(
            L10nAppProperties props,
            ObjectMapper objectMapper,
            ObjectProvider<RestClient.Builder> builderProvider,
            int maxResponseBytes
    ) {
        if (maxResponseBytes <= 0) {
            throw new IllegalArgumentException("maxResponseBytes must be positive: " + maxResponseBytes);
        }
        this.objectMapper = objectMapper;
        this.maxResponseBytes = maxResponseBytes;
        RestClient.Builder builder = builderProvider.getIfAvailable(RestSonarApiClient::defaultRestClientBuilder);
        this.restClient = builder.baseUrl(props.getApiUrl()).build();
    }

    private static RestClient.Builder defaultRestClientBuilder() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(DEFAULT_CONNECT_TIMEOUT)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(DEFAULT_READ_TIMEOUT);
        return RestClient.builder().requestFactory(factory);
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
            org.springframework.http.client.ClientHttpResponse response,
            AtomicReference<IOException> ceilingViolation
    ) throws IOException {
        if (response.getStatusCode().isError()) {
            throw new IllegalStateException(
                    "SonarQube API request failed (" + uri + "): HTTP " + response.getStatusCode().value());
        }
        long contentLength = response.getHeaders().getContentLength();
        if (contentLength > maxResponseBytes) {
            IOException over = new IOException(
                    "SonarQube API response Content-Length (" + contentLength
                            + ") exceeds maximum allowed bytes: " + maxResponseBytes);
            ceilingViolation.set(over);
            throw new UncheckedIOException(over);
        }
        try {
            byte[] bodyBytes = BoundedByteStreams.readAllBounded(
                    response.getBody(),
                    maxResponseBytes,
                    "SonarQube API response"
            );
            return objectMapper.readTree(new String(bodyBytes, resolveCharset(response.getHeaders().getContentType())));
        } catch (IOException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("exceeds maximum allowed bytes")) {
                ceilingViolation.set(ex);
            }
            throw new UncheckedIOException(ex);
        }
    }

    private static Charset resolveCharset(MediaType contentType) {
        return contentType != null && contentType.getCharset() != null
                ? contentType.getCharset()
                : StandardCharsets.UTF_8;
    }
}
