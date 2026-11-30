package io.github.jaeseongs95.sonarkotranslator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class H2GatewayRoutesIntegrationTest {

    private static HttpServer mockUpstream;
    private static int mockPort;
    private static final String DB_NAME = "gw_" + UUID.randomUUID().toString().replace("-", "");

    private static synchronized int ensureMockUpstream() throws Exception {
        if (mockUpstream == null) {
            mockUpstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            mockUpstream.createContext("/api/rules/show", ex -> {
                byte[] b = """
                        {"rule":{"key":"java:S100","name":"Method names","descriptionSections":[{"key":"how_to_fix","content":"<p>English</p>"}]}}
                        """.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            });
            mockUpstream.createContext("/api/system/status", ex -> {
                byte[] b = "{\"status\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            });
            mockUpstream.start();
            mockPort = mockUpstream.getAddress().getPort();
        }
        return mockPort;
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) throws Exception {
        int port = ensureMockUpstream();
        r.add("spring.datasource.url", () -> "jdbc:h2:mem:" + DB_NAME + ";DB_CLOSE_DELAY=-1");
        r.add("spring.datasource.username", () -> "sa");
        r.add("spring.datasource.password", () -> "");
        r.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
        r.add("sonar.l10n.upstream-url", () -> "http://127.0.0.1:" + port);
        r.add("sonar.l10n.api-url", () -> "http://127.0.0.1:" + port);
        r.add("sonar.l10n.reload-interval-ms", () -> "600000");
    }

    @AfterAll
    static void stopMock() {
        if (mockUpstream != null) {
            mockUpstream.stop(0);
            mockUpstream = null;
        }
    }

    @LocalServerPort
    private int serverPort;

    @Autowired
    private JdbcClient jdbc;

    @Test
    void routesKoreanTransformedAndPassthroughRequests() throws Exception {
        jdbc.sql("""
                INSERT INTO rule_l10n_ko (rule_key, section_key, context_key, language, src_sha256, src_text, ko_text, status, sonar_version)
                VALUES ('java:S100', '__name__', '', 'java', ?, 'Method names', '메서드 명명', 'TRANSLATED', '26.11')
                """).param(HashUtils.sha256("Method names")).update();

        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> reload = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/_l10n/reload"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, reload.statusCode());

        HttpResponse<String> ko = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/show?rule=java:S100"))
                .header("Accept-Language", "ko-KR").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, ko.statusCode());
        assertTrue(ko.body().contains("메서드 명명"));

        HttpResponse<String> passthrough = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/system/status"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, passthrough.statusCode());
        assertTrue(passthrough.body().contains("\"status\":\"UP\""));
    }
}
