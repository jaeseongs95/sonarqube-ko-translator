package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import io.github.jaeseongs95.sonarkotranslator.SonarKoTranslatorApplication;
import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.AbstractClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

class RestSonarApiClientTest {

    @Test
    void enforcesContentLengthAndChunkedStreamingResponseCeilingsOnBothEndpoints() throws Exception {
        ObjectProvider<RestClient.Builder> emptyProvider =
                new DefaultListableBeanFactory().getBeanProvider(RestClient.Builder.class);
        ObjectMapper mapper = new ObjectMapper();

        assertThatThrownBy(() -> new RestSonarApiClient(
                new L10nAppProperties(), mapper, emptyProvider, 0, Duration.ofSeconds(1), Duration.ofSeconds(1)))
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

        RestSonarApiClient cancelClient = new RestSonarApiClient(
                props, mapper, null, cancelOnCloseFactory, 64);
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

        RestSonarApiClient brokenClient = new RestSonarApiClient(
                props, mapper, null, brokenBodyFactory, 64);
        assertThatThrownBy(brokenClient::fetchVersion)
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("connection reset by peer");

        // closeBodyQuietly tolerates null body and IOException thrown from body.close() without masking primary error
        ClientHttpRequestFactory nullBodyErrorFactory = stubRequestFactory(
                HttpStatus.INTERNAL_SERVER_ERROR, overHeaders, null, () -> {});
        RestSonarApiClient nullBodyClient = new RestSonarApiClient(props, mapper, null, nullBodyErrorFactory, 64);
        assertThatThrownBy(nullBodyClient::fetchVersion)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 500");

        InputStream failingCloseBody = new InputStream() {
            @Override
            public int read() {
                return -1;
            }

            @Override
            public void close() throws IOException {
                throw new IOException("close failure");
            }
        };
        ClientHttpRequestFactory closeErrorFactory = stubRequestFactory(
                HttpStatus.INTERNAL_SERVER_ERROR, overHeaders, failingCloseBody, () -> {});
        RestSonarApiClient closeErrorClient = new RestSonarApiClient(props, mapper, null, closeErrorFactory, 64);
        assertThatThrownBy(closeErrorClient::fetchVersion)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 500");

        assertThatThrownBy(() -> new RestSonarApiClient(props, mapper, null, (ClientHttpRequestFactory) null, 64))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RestSonarApiClient.createTimeoutRequestFactory(null, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RestSonarApiClient.createTimeoutRequestFactory(Duration.ZERO, Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RestSonarApiClient.createTimeoutRequestFactory(Duration.ofSeconds(-1), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RestSonarApiClient.createTimeoutRequestFactory(Duration.ofSeconds(1), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RestSonarApiClient.createTimeoutRequestFactory(Duration.ofSeconds(1), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RestSonarApiClient.createTimeoutRequestFactory(Duration.ofSeconds(1), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void appliesConnectAndReadTimeoutsInSpringBootContextsAndAbortsStalledLoopbackServer() throws Exception {
        CountDownLatch releaseServer = new CountDownLatch(1);
        HttpServer stalledServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stalledServer.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "test-stalled-sonar-http");
            t.setDaemon(true);
            return t;
        }));
        stalledServer.createContext("/api/system/status", ex -> {
            try {
                releaseServer.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                ex.close();
            }
        });
        stalledServer.createContext("/api/l10n/index", ex -> {
            try {
                releaseServer.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } finally {
                ex.close();
            }
        });
        stalledServer.start();
        int stalledPort = stalledServer.getAddress().getPort();

        try {
            // 1) Real CLI runtime context (WebApplicationType.NONE): auto-configured RestClient.Builder exists with empty timeouts
            try (ConfigurableApplicationContext cliCtx = bootAppContext(
                    WebApplicationType.NONE, "rest_timeout_cli_none", "http://127.0.0.1:" + stalledPort)) {
                RestClient.Builder autoBuilder = cliCtx.getBean(RestClient.Builder.class);
                JdkClientHttpRequestFactory rawAutoFactory = extractJdkRequestFactory(autoBuilder.clone().build());
                assertThat(extractHttpClient(rawAutoFactory).connectTimeout())
                        .as("Spring Boot auto-configured RestClient.Builder has empty connectTimeout")
                        .isEmpty();
                assertThat(extractReadTimeout(rawAutoFactory))
                        .as("Spring Boot auto-configured RestClient.Builder has null readTimeout")
                        .isNull();

                RestSonarApiClient cliClient = cliCtx.getBean(RestSonarApiClient.class);
                assertEffectiveTimeouts(cliClient, Duration.ofSeconds(10), Duration.ofSeconds(30));

                // Live stalled loopback server must abort promptly when using the Spring auto-configured builder provider
                L10nAppProperties stalledProps = new L10nAppProperties();
                stalledProps.setApiUrl("http://127.0.0.1:" + stalledPort);
                RestSonarApiClient shortReadClient = new RestSonarApiClient(
                        stalledProps,
                        cliCtx.getBean(ObjectMapper.class),
                        cliCtx.getBeanProvider(RestClient.Builder.class),
                        RestSonarApiClient.DEFAULT_MAX_RESPONSE_BYTES,
                        Duration.ofSeconds(2),
                        Duration.ofMillis(300)
                );
                assertEffectiveTimeouts(shortReadClient, Duration.ofSeconds(2), Duration.ofMillis(300));

                long startNs = System.nanoTime();
                assertThatThrownBy(shortReadClient::fetchVersion)
                        .isInstanceOf(ResourceAccessException.class)
                        .hasRootCauseInstanceOf(HttpTimeoutException.class);
                assertThatThrownBy(shortReadClient::fetchKoMessages)
                        .isInstanceOf(ResourceAccessException.class)
                        .hasRootCauseInstanceOf(HttpTimeoutException.class);
                long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
                assertThat(elapsedMs)
                        .as("Read timeout must abort stalled loopback server promptly")
                        .isLessThan(3_000L);
            }

            // 2) Real web proxy runtime context (WebApplicationType.SERVLET)
            try (ConfigurableApplicationContext webCtx = bootAppContext(
                    WebApplicationType.SERVLET, "rest_timeout_web_servlet", "http://127.0.0.1:" + stalledPort)) {
                RestSonarApiClient webClient = webCtx.getBean(RestSonarApiClient.class);
                assertEffectiveTimeouts(webClient, Duration.ofSeconds(10), Duration.ofSeconds(30));
            }
        } finally {
            releaseServer.countDown();
            stalledServer.stop(0);
        }
    }

    @Test
    void abortsRejectedOversizedAndErrorResponsesImmediatelyWithoutDrainingBody() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectProvider<RestClient.Builder> emptyProvider =
                new DefaultListableBeanFactory().getBeanProvider(RestClient.Builder.class);
        long hundredMiB = 100L * 1024 * 1024;
        long maxAllowedDrainBytes = 10L * 1024 * 1024;

        // 1) Content-Length 100 MiB stream: must abort connection promptly without draining 100 MiB
        RawResponseOutcome clStream = executeAgainstRawLoopbackServer(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                            + hundredMiB + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    streamPadding(out, hundredMiB, bytesSent);
                },
                RestSonarApiClient::fetchVersion
        );
        assertThat(clStream.thrown()).isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("Content-Length")
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(clStream.bytesSent())
                .as("Rejected oversized Content-Length response must not be drained to EOF")
                .isLessThan(maxAllowedDrainBytes);
        assertThat(clStream.elapsedMs()).isLessThan(2_000L);

        // 2) Content-Length 512 MiB stalled after headers: must return immediately rather than waiting for readTimeout
        RawResponseOutcome clStalled = executeAgainstRawLoopbackServer(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                            + (512L * 1024 * 1024) + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    release.await(4, TimeUnit.SECONDS);
                },
                RestSonarApiClient::fetchKoMessages
        );
        assertThat(clStalled.thrown()).isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("Content-Length")
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(clStalled.elapsedMs())
                .as("Rejected oversized Content-Length must abort immediately without blocking on stalled body")
                .isLessThan(1_500L);

        // 3) Chunked 100 MiB stream: must abort promptly after exceeding 1024 bytes without draining 100 MiB
        RawResponseOutcome chunkedStream = executeAgainstRawLoopbackServer(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n"
                            + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    streamChunkedPadding(out, hundredMiB, bytesSent);
                },
                RestSonarApiClient::fetchKoMessages
        );
        assertThat(chunkedStream.thrown()).isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(chunkedStream.bytesSent())
                .as("Rejected oversized chunked response must not be drained to EOF")
                .isLessThan(maxAllowedDrainBytes);
        assertThat(chunkedStream.elapsedMs()).isLessThan(2_000L);

        // 4) Slow/stalled chunked stream after first 2 KiB chunk: must abort immediately instead of waiting for readTimeout
        RawResponseOutcome chunkedStalled = executeAgainstRawLoopbackServer(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n"
                            + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    byte[] chunk = ("{\"version\":\"" + "x".repeat(2030) + "\"}").getBytes(StandardCharsets.US_ASCII);
                    out.write((Integer.toHexString(chunk.length) + "\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.write(chunk);
                    out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    bytesSent.addAndGet(chunk.length);
                    release.await(4, TimeUnit.SECONDS);
                },
                RestSonarApiClient::fetchVersion
        );
        assertThat(chunkedStalled.thrown()).isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(chunkedStalled.elapsedMs())
                .as("Rejected chunked response must abort immediately without blocking on stalled follow-up chunks")
                .isLessThan(1_500L);

        // 5) HTTP 500 + 100 MiB error body: must abort without draining 100 MiB
        RawResponseOutcome http500Stream = executeAgainstRawLoopbackServer(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 500 Internal Server Error\r\nContent-Type: text/plain\r\nContent-Length: "
                            + hundredMiB + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    streamPadding(out, hundredMiB, bytesSent);
                },
                RestSonarApiClient::fetchVersion
        );
        assertThat(http500Stream.thrown()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 500");
        assertThat(http500Stream.bytesSent())
                .as("Rejected HTTP 500 error body must not be drained to EOF")
                .isLessThan(maxAllowedDrainBytes);
        assertThat(http500Stream.elapsedMs()).isLessThan(2_000L);

        // 6) HTTP 500 stalled after headers: must abort immediately without waiting for readTimeout
        RawResponseOutcome http500Stalled = executeAgainstRawLoopbackServer(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 500 Internal Server Error\r\nContent-Type: text/plain\r\nContent-Length: "
                            + hundredMiB + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    release.await(4, TimeUnit.SECONDS);
                },
                RestSonarApiClient::fetchVersion
        );
        assertThat(http500Stalled.thrown()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 500");
        assertThat(http500Stalled.elapsedMs())
                .as("Rejected HTTP 500 must abort immediately without blocking on stalled error body")
                .isLessThan(1_500L);
    }

    @Test
    void rejectsNon2xxRedirectNoContentAndBlankResponsesWithoutDrainingBody() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectProvider<RestClient.Builder> emptyProvider =
                new DefaultListableBeanFactory().getBeanProvider(RestClient.Builder.class);
        long hundredMiB = 100L * 1024 * 1024;
        long maxAllowedDrainBytes = 10L * 1024 * 1024;

        // 1) HTTP 302 empty redirect: both endpoints must throw IllegalStateException containing HTTP 302
        for (java.util.function.Consumer<RestSonarApiClient> call : List.<java.util.function.Consumer<RestSonarApiClient>>of(
                RestSonarApiClient::fetchVersion, RestSonarApiClient::fetchKoMessages)) {
            RawResponseOutcome redirectEmpty = executeAgainstRawLoopbackServer(
                    mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                    (out, bytesSent, release) -> {
                        out.write(("HTTP/1.1 302 Found\r\nLocation: https://example.invalid/login\r\n"
                                + "Content-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                    },
                    call
            );
            assertThat(redirectEmpty.thrown())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("HTTP 302");
        }

        // 2) HTTP 302 with oversized 100 MiB body: both endpoints must reject and abort without draining
        for (java.util.function.Consumer<RestSonarApiClient> call : List.<java.util.function.Consumer<RestSonarApiClient>>of(
                RestSonarApiClient::fetchVersion, RestSonarApiClient::fetchKoMessages)) {
            RawResponseOutcome redirectLarge = executeAgainstRawLoopbackServer(
                    mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                    (out, bytesSent, release) -> {
                        out.write(("HTTP/1.1 302 Found\r\nLocation: https://example.invalid/login\r\n"
                                + "Content-Type: text/html\r\nContent-Length: " + hundredMiB
                                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                        streamPadding(out, hundredMiB, bytesSent);
                    },
                    call
            );
            assertThat(redirectLarge.thrown())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("HTTP 302");
            assertThat(redirectLarge.bytesSent())
                    .as("Rejected HTTP 302 body must not be drained to EOF")
                    .isLessThan(maxAllowedDrainBytes);
            assertThat(redirectLarge.elapsedMs()).isLessThan(2_000L);
        }

        // 3) HTTP 204 No Content: both endpoints must throw IllegalStateException containing HTTP 204
        for (java.util.function.Consumer<RestSonarApiClient> call : List.<java.util.function.Consumer<RestSonarApiClient>>of(
                RestSonarApiClient::fetchVersion, RestSonarApiClient::fetchKoMessages)) {
            RawResponseOutcome noContent = executeAgainstRawLoopbackServer(
                    mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                    (out, bytesSent, release) -> {
                        out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                                .getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                    },
                    call
            );
            assertThat(noContent.thrown())
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("HTTP 204");
        }

        // 4) HTTP 200 with empty or whitespace-only body: both endpoints must reject instead of returning unknown/empty map
        for (String blankBody : List.of("", "   \r\n")) {
            byte[] payload = blankBody.getBytes(StandardCharsets.UTF_8);
            for (java.util.function.Consumer<RestSonarApiClient> call : List.<java.util.function.Consumer<RestSonarApiClient>>of(
                    RestSonarApiClient::fetchVersion, RestSonarApiClient::fetchKoMessages)) {
                RawResponseOutcome emptyOk = executeAgainstRawLoopbackServer(
                        mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                        (out, bytesSent, release) -> {
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                                    + payload.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                            if (payload.length > 0) {
                                out.write(payload);
                            }
                            out.flush();
                        },
                        call
                );
                assertThat(emptyOk.thrown())
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("HTTP 200");
            }
        }

        // 5) HTTP 1xx informational status and 204 via stub ClientHttpResponse: verify stream close and status code
        L10nAppProperties stubProps = new L10nAppProperties();
        stubProps.setApiUrl("http://127.0.0.1:9000");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        AtomicBoolean bodyClosed1xx = new AtomicBoolean();
        RestSonarApiClient client1xx = new RestSonarApiClient(
                stubProps, mapper, null,
                stubRequestFactory(HttpStatus.EARLY_HINTS, headers, trackingCloseStream(bodyClosed1xx), () -> {}),
                1024
        );
        assertThatThrownBy(client1xx::fetchVersion)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 103");
        assertThat(bodyClosed1xx.get()).isTrue();

        AtomicBoolean bodyClosed204 = new AtomicBoolean();
        RestSonarApiClient client204 = new RestSonarApiClient(
                stubProps, mapper, null,
                stubRequestFactory(HttpStatus.NO_CONTENT, headers, trackingCloseStream("{}", bodyClosed204), () -> {}),
                1024
        );
        assertThatThrownBy(client204::fetchKoMessages)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 204");
        assertThat(bodyClosed204.get()).isTrue();
    }

    @Test
    void abortsKeepAliveRejectedResponsesWithoutDrainingAndReusesClientForSubsequentOkRequest() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        ObjectProvider<RestClient.Builder> emptyProvider =
                new DefaultListableBeanFactory().getBeanProvider(RestClient.Builder.class);
        long hundredMiB = 100L * 1024 * 1024;
        long maxAllowedDrainBytes = 10L * 1024 * 1024;

        // 1) HTTP/1.1 Connection: keep-alive + oversized Content-Length (100 MiB) -> abort + immediate 200 OK reuse
        KeepAliveOutcome clKeepAlive = executeKeepAliveAbortThenOk(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: "
                            + hundredMiB + "\r\nConnection: keep-alive\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    streamPadding(out, hundredMiB, bytesSent);
                },
                RestSonarApiClient::fetchVersion
        );
        assertThat(clKeepAlive.firstThrown())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("Content-Length")
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(clKeepAlive.firstBytesSent()).isLessThan(maxAllowedDrainBytes);
        assertThat(clKeepAlive.firstElapsedMs()).isLessThan(2_000L);
        assertThat(clKeepAlive.followUpVersion()).isEqualTo("26.12.0.136340");
        assertThat(clKeepAlive.followUpMessages()).isEqualTo(Map.of("cancel", "취소"));
        assertThat(clKeepAlive.acceptedConnections()).isGreaterThanOrEqualTo(2);

        // 2) HTTP/1.1 Connection: keep-alive + chunked 100 MiB -> abort + immediate 200 OK reuse
        KeepAliveOutcome chunkedKeepAlive = executeKeepAliveAbortThenOk(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n"
                            + "Connection: keep-alive\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    streamChunkedPadding(out, hundredMiB, bytesSent);
                },
                RestSonarApiClient::fetchKoMessages
        );
        assertThat(chunkedKeepAlive.firstThrown())
                .isInstanceOf(UncheckedIOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(chunkedKeepAlive.firstBytesSent()).isLessThan(maxAllowedDrainBytes);
        assertThat(chunkedKeepAlive.firstElapsedMs()).isLessThan(2_000L);
        assertThat(chunkedKeepAlive.followUpVersion()).isEqualTo("26.12.0.136340");
        assertThat(chunkedKeepAlive.followUpMessages()).isEqualTo(Map.of("cancel", "취소"));
        assertThat(chunkedKeepAlive.acceptedConnections()).isGreaterThanOrEqualTo(2);

        // 3) HTTP/1.1 Connection: keep-alive + HTTP 500 100 MiB -> abort + immediate 200 OK reuse
        KeepAliveOutcome http500KeepAlive = executeKeepAliveAbortThenOk(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 500 Internal Server Error\r\nContent-Type: text/plain\r\nContent-Length: "
                            + hundredMiB + "\r\nConnection: keep-alive\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    streamPadding(out, hundredMiB, bytesSent);
                },
                RestSonarApiClient::fetchVersion
        );
        assertThat(http500KeepAlive.firstThrown())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 500");
        assertThat(http500KeepAlive.firstBytesSent()).isLessThan(maxAllowedDrainBytes);
        assertThat(http500KeepAlive.firstElapsedMs()).isLessThan(2_000L);
        assertThat(http500KeepAlive.followUpVersion()).isEqualTo("26.12.0.136340");
        assertThat(http500KeepAlive.followUpMessages()).isEqualTo(Map.of("cancel", "취소"));
        assertThat(http500KeepAlive.acceptedConnections()).isGreaterThanOrEqualTo(2);

        // 4) HTTP/1.1 Connection: keep-alive + HTTP 302 100 MiB -> abort + immediate 200 OK reuse
        KeepAliveOutcome http302KeepAlive = executeKeepAliveAbortThenOk(
                mapper, emptyProvider, 1024, Duration.ofSeconds(5),
                (out, bytesSent, release) -> {
                    out.write(("HTTP/1.1 302 Found\r\nLocation: https://example.invalid/login\r\n"
                            + "Content-Type: text/html\r\nContent-Length: " + hundredMiB
                            + "\r\nConnection: keep-alive\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    out.flush();
                    streamPadding(out, hundredMiB, bytesSent);
                },
                RestSonarApiClient::fetchKoMessages
        );
        assertThat(http302KeepAlive.firstThrown())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HTTP 302");
        assertThat(http302KeepAlive.firstBytesSent()).isLessThan(maxAllowedDrainBytes);
        assertThat(http302KeepAlive.firstElapsedMs()).isLessThan(2_000L);
        assertThat(http302KeepAlive.followUpVersion()).isEqualTo("26.12.0.136340");
        assertThat(http302KeepAlive.followUpMessages()).isEqualTo(Map.of("cancel", "취소"));
        assertThat(http302KeepAlive.acceptedConnections()).isGreaterThanOrEqualTo(2);
    }

    private record KeepAliveOutcome(
            Throwable firstThrown,
            long firstBytesSent,
            long firstElapsedMs,
            String followUpVersion,
            Map<String, String> followUpMessages,
            int acceptedConnections
    ) {
    }

    private static KeepAliveOutcome executeKeepAliveAbortThenOk(
            ObjectMapper mapper,
            ObjectProvider<RestClient.Builder> builderProvider,
            int maxResponseBytes,
            Duration readTimeout,
            RawServerWriter firstResponseWriter,
            java.util.function.Consumer<RestSonarApiClient> firstInvocation
    ) throws Exception {
        AtomicLong firstBytesSent = new AtomicLong();
        AtomicInteger acceptedConnections = new AtomicInteger();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch firstHandlerDone = new CountDownLatch(1);
        List<Thread> workerThreads = new CopyOnWriteArrayList<>();

        try (ServerSocket serverSocket = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            Thread acceptThread = Thread.ofPlatform().daemon(true).name("raw-sonar-keepalive-accept").start(() -> {
                while (!serverSocket.isClosed()) {
                    try {
                        Socket client = serverSocket.accept();
                        int connIndex = acceptedConnections.incrementAndGet();
                        Thread worker = Thread.ofPlatform().daemon(true)
                                .name("raw-sonar-keepalive-conn-" + connIndex)
                                .start(() -> handleKeepAliveConnection(
                                        client, connIndex, firstResponseWriter,
                                        firstBytesSent, release, firstHandlerDone));
                        workerThreads.add(worker);
                    } catch (IOException ignored) {
                        // ServerSocket closed during shutdown
                        break;
                    }
                }
            });

            L10nAppProperties props = new L10nAppProperties();
            props.setApiUrl("http://127.0.0.1:" + serverSocket.getLocalPort());
            RestSonarApiClient client = new RestSonarApiClient(
                    props, mapper, builderProvider, maxResponseBytes, Duration.ofSeconds(2), readTimeout);

            long startNs = System.nanoTime();
            Throwable caught = null;
            try {
                firstInvocation.accept(client);
            } catch (Throwable t) {
                caught = t;
            }
            long firstElapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            release.countDown();
            assertThat(firstHandlerDone.await(5, TimeUnit.SECONDS))
                    .as("Aborted keep-alive server handler should observe client disconnect promptly")
                    .isTrue();

            long followUpStartNs = System.nanoTime();
            String followUpVersion = client.fetchVersion();
            Map<String, String> followUpMessages = client.fetchKoMessages();
            long followUpElapsedMs = (System.nanoTime() - followUpStartNs) / 1_000_000L;
            assertThat(followUpElapsedMs)
                    .as("Subsequent 200 OK calls on the same RestSonarApiClient instance must succeed promptly")
                    .isLessThan(2_000L);

            serverSocket.close();
            acceptThread.join(1_000L);
            for (Thread worker : workerThreads) {
                worker.join(1_000L);
            }
            return new KeepAliveOutcome(
                    caught,
                    firstBytesSent.get(),
                    firstElapsedMs,
                    followUpVersion,
                    followUpMessages,
                    acceptedConnections.get()
            );
        }
    }

    private static void handleKeepAliveConnection(
            Socket socket,
            int connIndex,
            RawServerWriter firstResponseWriter,
            AtomicLong firstBytesSent,
            CountDownLatch release,
            CountDownLatch firstHandlerDone
    ) {
        try (Socket client = socket) {
            client.setSoTimeout(3_000);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            if (connIndex == 1) {
                try {
                    if (readHttpRequestHead(in) != null) {
                        firstResponseWriter.respond(out, firstBytesSent, release);
                    }
                } finally {
                    firstHandlerDone.countDown();
                }
                return;
            }
            String requestHead;
            while ((requestHead = readHttpRequestHead(in)) != null) {
                byte[] body = requestHead.contains("/api/l10n/index")
                        ? "{\"messages\":{\"cancel\":\"취소\"}}".getBytes(StandardCharsets.UTF_8)
                        : "{\"version\":\"26.12.0.136340\"}".getBytes(StandardCharsets.UTF_8);
                String headers = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=UTF-8\r\n"
                        + "Content-Length: " + body.length + "\r\nConnection: keep-alive\r\n\r\n";
                out.write(headers.getBytes(StandardCharsets.US_ASCII));
                out.write(body);
                out.flush();
            }
        } catch (Exception ignored) {
            // Expected on aborted connection or idle keep-alive close
        }
    }

    private static String readHttpRequestHead(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int matched = 0;
        int b;
        while ((b = in.read()) != -1) {
            sb.append((char) b);
            if ((matched == 0 || matched == 2) && b == '\r') {
                matched++;
            } else if ((matched == 1 || matched == 3) && b == '\n') {
                matched++;
            } else {
                matched = (b == '\r') ? 1 : 0;
            }
            if (matched == 4) {
                return sb.toString();
            }
        }
        return null;
    }

    private static InputStream trackingCloseStream(AtomicBoolean closedFlag) {
        return trackingCloseStream("", closedFlag);
    }

    private static InputStream trackingCloseStream(String payload, AtomicBoolean closedFlag) {
        ByteArrayInputStream delegate = new ByteArrayInputStream(payload.getBytes(StandardCharsets.UTF_8));
        return new InputStream() {
            @Override
            public int read() {
                return delegate.read();
            }

            @Override
            public void close() {
                closedFlag.set(true);
            }
        };
    }

    @FunctionalInterface
    private interface RawServerWriter {
        void respond(OutputStream out, AtomicLong bytesSent, CountDownLatch release) throws Exception;
    }

    private record RawResponseOutcome(Throwable thrown, long bytesSent, long elapsedMs) {
    }

    private static RawResponseOutcome executeAgainstRawLoopbackServer(
            ObjectMapper mapper,
            ObjectProvider<RestClient.Builder> builderProvider,
            int maxResponseBytes,
            Duration readTimeout,
            RawServerWriter serverWriter,
            java.util.function.Consumer<RestSonarApiClient> invocation
    ) throws Exception {
        AtomicLong bytesSent = new AtomicLong();
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch handlerDone = new CountDownLatch(1);
        try (ServerSocket serverSocket = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            Thread serverThread = Thread.ofPlatform().daemon(true).name("raw-sonar-api-test").start(() -> {
                try (Socket client = serverSocket.accept()) {
                    InputStream in = client.getInputStream();
                    byte[] reqBuf = new byte[1024];
                    int matched = 0;
                    while (matched < 4) {
                        int n = in.read(reqBuf);
                        if (n == -1) {
                            break;
                        }
                        for (int i = 0; i < n; i++) {
                            byte b = reqBuf[i];
                            if ((matched == 0 || matched == 2) && b == '\r') {
                                matched++;
                            } else if ((matched == 1 || matched == 3) && b == '\n') {
                                matched++;
                            } else {
                                matched = (b == '\r') ? 1 : 0;
                            }
                        }
                    }
                    serverWriter.respond(client.getOutputStream(), bytesSent, release);
                } catch (Exception ignored) {
                    // Expected IOException/SocketException when client aborts rejected response stream
                } finally {
                    handlerDone.countDown();
                }
            });

            L10nAppProperties props = new L10nAppProperties();
            props.setApiUrl("http://127.0.0.1:" + serverSocket.getLocalPort());
            RestSonarApiClient client = new RestSonarApiClient(
                    props, mapper, builderProvider, maxResponseBytes, Duration.ofSeconds(2), readTimeout);

            long startNs = System.nanoTime();
            Throwable caught = null;
            try {
                invocation.accept(client);
            } catch (Throwable t) {
                caught = t;
            }
            long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
            release.countDown();
            assertThat(handlerDone.await(5, TimeUnit.SECONDS))
                    .as("Raw server handler should terminate after client abort")
                    .isTrue();
            serverThread.join(1_000L);
            return new RawResponseOutcome(caught, bytesSent.get(), elapsedMs);
        }
    }

    private static void streamPadding(OutputStream out, long totalBytes, AtomicLong bytesSent) throws IOException {
        byte[] pad = " ".repeat(64 * 1024).getBytes(StandardCharsets.US_ASCII);
        long remaining = totalBytes;
        while (remaining > 0) {
            int n = (int) Math.min(pad.length, remaining);
            out.write(pad, 0, n);
            bytesSent.addAndGet(n);
            remaining -= n;
        }
        out.flush();
    }

    private static void streamChunkedPadding(OutputStream out, long totalBytes, AtomicLong bytesSent) throws IOException {
        byte[] pad = " ".repeat(64 * 1024).getBytes(StandardCharsets.US_ASCII);
        byte[] crlf = "\r\n".getBytes(StandardCharsets.US_ASCII);
        long remaining = totalBytes;
        while (remaining > 0) {
            int n = (int) Math.min(pad.length, remaining);
            out.write((Integer.toHexString(n) + "\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(pad, 0, n);
            out.write(crlf);
            bytesSent.addAndGet(n);
            remaining -= n;
        }
        out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
        out.flush();
    }

    private static ConfigurableApplicationContext bootAppContext(
            WebApplicationType webType,
            String dbName,
            String apiUrl
    ) {
        return new SpringApplicationBuilder(SonarKoTranslatorApplication.class)
                .web(webType)
                .run(
                        "--server.port=0",
                        "--spring.main.banner-mode=off",
                        "--spring.task.scheduling.enabled=false",
                        "--spring.datasource.url=jdbc:h2:mem:" + dbName
                                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                        "--spring.datasource.driver-class-name=org.h2.Driver",
                        "--spring.datasource.username=sa",
                        "--spring.datasource.password=",
                        "--spring.sql.init.mode=always",
                        "--sonar.l10n.api-url=" + apiUrl
                );
    }

    private static void assertEffectiveTimeouts(
            RestSonarApiClient client,
            Duration expectedConnect,
            Duration expectedRead
    ) {
        RestClient inner = (RestClient) ReflectionTestUtils.getField(client, "restClient");
        assertThat(inner).isNotNull();
        JdkClientHttpRequestFactory factory = extractJdkRequestFactory(inner);
        assertThat(extractHttpClient(factory).connectTimeout()).contains(expectedConnect);
        assertThat(extractReadTimeout(factory)).isEqualTo(expectedRead);
    }

    private static JdkClientHttpRequestFactory extractJdkRequestFactory(RestClient restClient) {
        Object factory = ReflectionTestUtils.getField(restClient, "clientRequestFactory");
        assertThat(factory).isInstanceOf(JdkClientHttpRequestFactory.class);
        return (JdkClientHttpRequestFactory) factory;
    }

    private static HttpClient extractHttpClient(JdkClientHttpRequestFactory factory) {
        Object client = ReflectionTestUtils.getField(factory, "httpClient");
        assertThat(client).isInstanceOf(HttpClient.class);
        return (HttpClient) client;
    }

    private static Duration extractReadTimeout(JdkClientHttpRequestFactory factory) {
        return (Duration) ReflectionTestUtils.getField(factory, "readTimeout");
    }

    private static ClientHttpRequestFactory stubRequestFactory(
            HttpHeaders responseHeaders,
            InputStream bodyStream,
            Runnable onClose
    ) {
        return stubRequestFactory(HttpStatus.OK, responseHeaders, bodyStream, onClose);
    }

    private static ClientHttpRequestFactory stubRequestFactory(
            HttpStatus status,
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
                        return status;
                    }

                    @Override
                    public String getStatusText() {
                        return status.getReasonPhrase();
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
