package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.AbstractClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

class RestSonarApiClientTest {

    @Test
    void enforcesContentLengthAndChunkedStreamingResponseCeilingsOnBothEndpoints() throws Exception {
        ObjectProvider<RestClient.Builder> emptyProvider =
                new DefaultListableBeanFactory().getBeanProvider(RestClient.Builder.class);
        ObjectMapper mapper = new ObjectMapper();

        assertThatThrownBy(() -> new RestSonarApiClient(new L10nAppProperties(), mapper, emptyProvider, 0))
                .isInstanceOf(IllegalArgumentException.class);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "test-sonar-http");
            t.setDaemon(true);
            return t;
        }));
        try {
            server.createContext("/ok/api/system/status", ex -> {
                byte[] b = "{\"version\":\"26.12.0.136340\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            });
            server.createContext("/ok/api/l10n/index", ex -> {
                byte[] b = "{\"messages\":{\"cancel\":\"취소\"}}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            });
            server.createContext("/err/api/system/status", ex -> {
                ex.sendResponseHeaders(503, -1);
                ex.close();
            });
            server.createContext("/cl-over/api/system/status", ex -> sendContentLengthOverflow(ex));
            server.createContext("/cl-over/api/l10n/index", ex -> sendContentLengthOverflow(ex));
            server.createContext("/chunked-512m/api/system/status", ex ->
                    sendChunkedPaddingOverflow(ex, "{\"version\":\"26.12\"}"));
            server.createContext("/chunked-512m/api/l10n/index", ex ->
                    sendChunkedPaddingOverflow(ex, "{\"messages\":{\"k\":\"v\"}}"));
            server.start();
            int port = server.getAddress().getPort();

            L10nAppProperties okProps = new L10nAppProperties();
            okProps.setApiUrl("http://127.0.0.1:" + port + "/ok");
            RestSonarApiClient okClient = new RestSonarApiClient(okProps, mapper, emptyProvider);
            assertThat(okClient.fetchVersion()).isEqualTo("26.12.0.136340");
            assertThat(okClient.fetchKoMessages()).isEqualTo(Map.of("cancel", "취소"));

            L10nAppProperties errProps = new L10nAppProperties();
            errProps.setApiUrl("http://127.0.0.1:" + port + "/err");
            RestSonarApiClient errClient = new RestSonarApiClient(errProps, mapper, emptyProvider);
            assertThatThrownBy(errClient::fetchVersion)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("503");

            L10nAppProperties clProps = new L10nAppProperties();
            clProps.setApiUrl("http://127.0.0.1:" + port + "/cl-over");
            RestSonarApiClient clClient = new RestSonarApiClient(clProps, mapper, emptyProvider);
            assertThatThrownBy(clClient::fetchVersion)
                    .isInstanceOf(UncheckedIOException.class)
                    .hasMessageContaining("Content-Length")
                    .hasMessageContaining("exceeds maximum allowed bytes");
            assertThatThrownBy(clClient::fetchKoMessages)
                    .isInstanceOf(UncheckedIOException.class)
                    .hasMessageContaining("Content-Length")
                    .hasMessageContaining("exceeds maximum allowed bytes");

            L10nAppProperties chunkProps = new L10nAppProperties();
            chunkProps.setApiUrl("http://127.0.0.1:" + port + "/chunked-512m");
            RestSonarApiClient chunkClient = new RestSonarApiClient(chunkProps, mapper, emptyProvider);
            long startNs = System.nanoTime();
            assertThatThrownBy(chunkClient::fetchVersion)
                    .isInstanceOf(UncheckedIOException.class)
                    .hasMessageContaining("exceeds maximum allowed bytes");
            assertThatThrownBy(chunkClient::fetchKoMessages)
                    .isInstanceOf(UncheckedIOException.class)
                    .hasMessageContaining("exceeds maximum allowed bytes");
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            assertThat(elapsedMs).as("Chunked overflow must abort promptly without draining 512 MiB").isLessThan(15_000L);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void preservesCeilingViolationWhenCloseThrowsCancellationAndPropagatesStreamReadErrors() {
        ObjectMapper mapper = new ObjectMapper();
        L10nAppProperties props = new L10nAppProperties();
        props.setApiUrl("http://127.0.0.1:9000");

        HttpHeaders overHeaders = new HttpHeaders();
        overHeaders.setContentType(MediaType.APPLICATION_JSON);
        overHeaders.setContentLength(1024L);
        ClientHttpRequestFactory cancelOnCloseFactory = stubRequestFactory(
                overHeaders,
                new ByteArrayInputStream(new byte[0]),
                () -> {
                    throw new ResourceAccessException("Request cancelled");
                }
        );

        DefaultListableBeanFactory cancelBf = new DefaultListableBeanFactory();
        cancelBf.registerSingleton("builder", RestClient.builder().requestFactory(cancelOnCloseFactory));
        RestSonarApiClient cancelClient = new RestSonarApiClient(
                props, mapper, cancelBf.getBeanProvider(RestClient.Builder.class), 64);
        assertThatThrownBy(cancelClient::fetchVersion)
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("Content-Length")
                .satisfies(ex -> assertThat(ex.getSuppressed())
                        .anyMatch(s -> s instanceof ResourceAccessException));

        HttpHeaders plainHeaders = new HttpHeaders();
        plainHeaders.setContentType(MediaType.APPLICATION_JSON);
        InputStream failingBody = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("connection reset by peer");
            }
        };
        ClientHttpRequestFactory brokenBodyFactory = stubRequestFactory(plainHeaders, failingBody, () -> {});

        DefaultListableBeanFactory brokenBf = new DefaultListableBeanFactory();
        brokenBf.registerSingleton("builder", RestClient.builder().requestFactory(brokenBodyFactory));
        RestSonarApiClient brokenClient = new RestSonarApiClient(
                props, mapper, brokenBf.getBeanProvider(RestClient.Builder.class), 64);
        assertThatThrownBy(brokenClient::fetchVersion)
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("connection reset by peer");
    }

    private static ClientHttpRequestFactory stubRequestFactory(
            HttpHeaders responseHeaders,
            InputStream bodyStream,
            Runnable onClose
    ) {
        return (URI uri, HttpMethod method) -> new AbstractClientHttpRequest() {
            @Override
            public HttpMethod getMethod() {
                return method;
            }

            @Override
            public URI getURI() {
                return uri;
            }

            @Override
            protected OutputStream getBodyInternal(HttpHeaders headers) {
                return OutputStream.nullOutputStream();
            }

            @Override
            protected ClientHttpResponse executeInternal(HttpHeaders headers) {
                return new ClientHttpResponse() {
                    @Override
                    public HttpStatusCode getStatusCode() {
                        return HttpStatus.OK;
                    }

                    @Override
                    public String getStatusText() {
                        return "OK";
                    }

                    @Override
                    public HttpHeaders getHeaders() {
                        return responseHeaders;
                    }

                    @Override
                    public InputStream getBody() {
                        return bodyStream;
                    }

                    @Override
                    public void close() {
                        onClose.run();
                    }
                };
            }
        };
    }

    private static void sendContentLengthOverflow(com.sun.net.httpserver.HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "application/json");
        long declared = RestSonarApiClient.DEFAULT_MAX_RESPONSE_BYTES + 1024L;
        ex.sendResponseHeaders(200, declared);
        byte[] pad = " ".repeat(8192).getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = ex.getResponseBody()) {
            os.write("{\"version\":\"26.12\"}".getBytes(StandardCharsets.UTF_8));
            os.flush();
            long remaining = declared - 19L;
            while (remaining > 0) {
                int chunk = (int) Math.min(pad.length, remaining);
                os.write(pad, 0, chunk);
                remaining -= chunk;
            }
        } catch (IOException ignored) {
            // Expected early close when client rejects declared Content-Length before reading body
        }
    }

    private static void sendChunkedPaddingOverflow(com.sun.net.httpserver.HttpExchange ex, String jsonPrefix)
            throws IOException {
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(200, 0);
        byte[] pad = " ".repeat(64 * 1024).getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(jsonPrefix.getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < 8 * 1024; i++) {
                os.write(pad);
            }
        } catch (IOException ignored) {
            // Expected early close when client hits 32 MiB + 1 byte
        }
    }
}
