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
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
