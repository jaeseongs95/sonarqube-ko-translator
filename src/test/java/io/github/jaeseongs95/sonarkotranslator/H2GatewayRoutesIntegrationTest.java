package io.github.jaeseongs95.sonarkotranslator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import io.github.jaeseongs95.sonarkotranslator.sync.IssueTemplateCompiler;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
                String query = ex.getRequestURI().getRawQuery();
                if (query != null && query.contains("rule=badstatus")) {
                    byte[] errHtml = "<html><body>Bad Gateway</body></html>".getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
                    ex.sendResponseHeaders(502, errHtml.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(errHtml);
                    }
                    return;
                }
                if (query != null && query.contains("rule=plain")) {
                    byte[] plain = "plain text rule payload".getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
                    ex.sendResponseHeaders(200, plain.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(plain);
                    }
                    return;
                }
                if (query != null && query.contains("rule=oversized")) {
                    String bigName = "Oversized " + "X".repeat(5000);
                    byte[] big = ("{\"rule\":{\"key\":\"java:S100\",\"name\":\"" + bigName + "\"}}")
                            .getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(200, big.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(big);
                    }
                    return;
                }
                byte[] b = """
                        {"rule":{"key":"java:S100","name":"Method names","descriptionSections":[{"key":"how_to_fix","content":"<p>English</p>"}]}}
                        """.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            });
            mockUpstream.createContext("/api/rules/search", ex -> {
                String query = ex.getRequestURI().getRawQuery();
                if (query != null && query.contains("auth=required")) {
                    byte[] unauthorized = "{\"errors\":[{\"msg\":\"Authentication is required\"}]}"
                            .getBytes(StandardCharsets.UTF_8);
                    ex.getResponseHeaders().set("Content-Type", "application/json");
                    ex.sendResponseHeaders(401, unauthorized.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(unauthorized);
                    }
                    return;
                }
                byte[] b = """
                        {"total":1,"rules":[{"key":"java:S100","name":"Method names","descriptionSections":[{"key":"how_to_fix","content":"<p>English</p>"}]}]}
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
            mockUpstream.createContext("/api/ce/analysis_status", ex -> {
                byte[] b = """
                        {"component":{"key":"demo","name":"Demo","warnings":[{"key":"w1","message":"Missing blame information for 9 files. This may lead to some features not working correctly. Please check the analysis logs and refer to <a href=\\"https://docs.sonarsource.com/scm/\\" rel=\\"noopener noreferrer\\" target=\\"_blank\\">the documentation</a>.","dismissable":false}]}}
                        """.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            });
            mockUpstream.createContext("/api/l10n/index", ex -> {
                String query = ex.getRequestURI().getRawQuery();
                boolean hasConditionalHeader = ex.getRequestHeaders().containsKey("If-None-Match")
                        || ex.getRequestHeaders().containsKey("If-Modified-Since");
                if ((query != null && query.contains("ts=")) || hasConditionalHeader) {
                    ex.sendResponseHeaders(304, -1);
                    ex.close();
                    return;
                }
                byte[] b = """
                        {"effectiveLocale":"en","messages":{"core.ok":"OK","untranslated.key":"English only"}}
                        """.getBytes(StandardCharsets.UTF_8);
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
        r.add("sonar.l10n.max-transform-bytes", () -> "4096");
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
    void routesKoreanTransformedPassthroughAndAdminProtection() throws Exception {
        jdbc.sql("""
                INSERT INTO rule_l10n_ko (rule_key, section_key, context_key, language, src_sha256, src_text, ko_text, status, sonar_version)
                VALUES ('java:S100', '__name__', '', 'java', ?, 'Method names', '메서드 명명', 'TRANSLATED', '26.11')
                """).param(HashUtils.sha256("Method names")).update();

        String blameSrc = "Missing blame information for {0} {1}. This may lead to some features not working correctly. Please check the analysis logs and refer to <a href=\"{2}\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>.";
        String blameRegex = new IssueTemplateCompiler().compileWarning("__analysis_warning__", blameSrc).matchRegex();
        jdbc.sql("""
                INSERT INTO issue_msg_template_ko (rule_key, template_sha256, src_template, match_regex, ko_template, priority, status, sonar_version)
                VALUES ('__analysis_warning__', ?, ?, ?, ?, 60, 'TRANSLATED', '26.11')
                """).params(
                HashUtils.sha256(blameSrc),
                blameSrc,
                blameRegex,
                "$1개 파일에 대한 blame 정보가 누락되었습니다. 이로 인해 일부 기능이 올바르게 작동하지 않을 수 있습니다. 분석 로그를 확인하고 <a href=\"$3\" rel=\"noopener noreferrer\" target=\"_blank\">문서</a>를 참조하세요."
        ).update();

        jdbc.sql("""
                INSERT INTO ui_l10n_ko (msg_key, source_type, category, src_sha256, src_text, ko_text, status, sonar_version)
                VALUES ('core.ok', 'UI_CORE', 'core', ?, 'OK', '확인', 'TRANSLATED', '26.11'),
                       ('fe.only', 'UI_FRONTEND', 'fe', ?, 'Frontend', '프론트엔드', 'TRANSLATED', '26.11'),
                       ('property.a.name', 'SETTING', 'general', ?, 'Setting A', '설정 A', 'TRANSLATED', '26.11')
                """).params(HashUtils.sha256("OK"), HashUtils.sha256("Frontend"), HashUtils.sha256("Setting A")).update();

        HttpClient http = HttpClient.newHttpClient();

        // Direct loopback admin & actuator endpoints succeed; proxied forwarding headers are blocked with 403
        HttpResponse<String> reload = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/_l10n/reload"))
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, reload.statusCode());
        assertTrue(reload.body().contains("\"uiMessages\":3"));

        HttpResponse<String> healthDirect = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/actuator/health"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, healthDirect.statusCode());
        assertTrue(healthDirect.body().contains("\"status\":\"UP\""));

        HttpResponse<String> reloadProxied = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/_l10n/reload"))
                .header("X-Forwarded-For", "198.51.100.10")
                .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, reloadProxied.statusCode());

        HttpResponse<String> healthProxied = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/actuator/health"))
                .header("X-Real-IP", "198.51.100.10")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, healthProxied.statusCode());

        HttpResponse<String> infoProxied = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/actuator/info"))
                .header("Forwarded", "for=198.51.100.10")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, infoProxied.statusCode());

        HttpResponse<String> spoofedLoopbackForward = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/actuator/health"))
                .header("X-Forwarded-For", "127.0.0.1")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, spoofedLoopbackForward.statusCode());

        // Real Tomcat 11 matrix parameters, percent-encoding, root paths, and ForwardedHeaderFilter spoofing
        for (String getPath : List.of(
                "/actuator;a=1/health",
                "/%61ctuator/health",
                "/actuator;a=1",
                "/actuator;a=%5c../health",
                "/actuator;a=%252f../health"
        )) {
            HttpResponse<String> xffBlocked = http.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + serverPort + getPath))
                    .header("X-Forwarded-For", "127.0.0.1")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, xffBlocked.statusCode());

            HttpResponse<String> forwardedBlocked = http.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + serverPort + getPath))
                    .header("Forwarded", "for=127.0.0.1")
                    .GET().build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, forwardedBlocked.statusCode());
        }

        HttpResponse<String> rootActuatorHostHeader = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/actuator;a=1"))
                .header("X-Forwarded-Host", "evil.example")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(403, rootActuatorHostHeader.statusCode());

        for (String postPath : List.of(
                "/_l10n;a=1/reload",
                "/%5fl10n/reload",
                "/%5Fl10n/reload",
                "/_l10n;a=1",
                "/_l10n;a=%252f../reload"
        )) {
            HttpResponse<String> postBlocked = http.send(HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + serverPort + postPath))
                    .header("X-Real-IP", "127.0.0.1")
                    .header("X-Forwarded-Host", "evil.example")
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(403, postBlocked.statusCode());
        }

        try (Socket rawSocket = new Socket("127.0.0.1", serverPort)) {
            String rawRequest = "GET /foo/../actuator/health HTTP/1.1\r\n"
                    + "Host: 127.0.0.1:" + serverPort + "\r\n"
                    + "X-Forwarded-For: 127.0.0.1\r\n"
                    + "Connection: close\r\n\r\n";
            rawSocket.getOutputStream().write(rawRequest.getBytes(StandardCharsets.US_ASCII));
            rawSocket.getOutputStream().flush();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(rawSocket.getInputStream(), StandardCharsets.US_ASCII))) {
                String statusLine = br.readLine();
                assertTrue(statusLine != null && (statusLine.contains("403") || statusLine.contains("400")),
                        "Unexpected status line for dot-segment traversal: " + statusLine);
                assertFalse(statusLine.contains("200"));
            }
        }

        // Conditional headers If-None-Match / If-Modified-Since are stripped on ko-l10n-index
        HttpResponse<String> l10nKo = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/l10n/index?locale=ko-KR&ts=2099-01-01T00:00:00%2B0000"))
                .header("If-None-Match", "\"stale-etag\"")
                .header("If-Modified-Since", "Mon, 01 Jan 2024 00:00:00 GMT")
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, l10nKo.statusCode());
        assertTrue(l10nKo.body().contains("\"effectiveLocale\":\"ko\""));
        assertTrue(l10nKo.body().contains("\"core.ok\":\"확인\""));
        assertTrue(l10nKo.body().contains("\"fe.only\":\"프론트엔드\""));
        assertTrue(l10nKo.body().contains("\"property.a.name\":\"설정 A\""));
        assertTrue(l10nKo.body().contains("\"untranslated.key\":\"English only\""));

        HttpResponse<String> l10nEn = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/l10n/index?locale=en"))
                .header("Accept-Language", "ko-KR").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, l10nEn.statusCode());
        assertTrue(l10nEn.body().contains("\"effectiveLocale\":\"en\""));
        assertTrue(l10nEn.body().contains("\"core.ok\":\"OK\""));

        HttpResponse<String> l10nNoLocale = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/l10n/index"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, l10nNoLocale.statusCode());
        assertTrue(l10nNoLocale.body().contains("\"effectiveLocale\":\"en\""));

        // Non-2xx and non-JSON responses preserve Content-Type and body untouched; oversized bodies fail-open
        HttpResponse<String> badStatus = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/show?rule=badstatus"))
                .header("Accept-Language", "ko-KR").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(502, badStatus.statusCode());
        assertTrue(badStatus.headers().firstValue("Content-Type").orElse("").contains("text/html"));
        assertTrue(badStatus.body().contains("Bad Gateway"));

        HttpResponse<String> plainText = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/show?rule=plain"))
                .header("Accept-Language", "ko-KR").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, plainText.statusCode());
        assertTrue(plainText.headers().firstValue("Content-Type").orElse("").contains("text/plain"));
        assertEquals("plain text rule payload", plainText.body());

        HttpResponse<String> oversized = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/show?rule=oversized"))
                .header("Accept-Language", "ko-KR").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, oversized.statusCode());
        assertTrue(oversized.body().contains("Oversized X"));
        assertFalse(oversized.body().contains("메서드 명명"));

        HttpResponse<String> ko = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/show?rule=java:S100"))
                .header("Accept-Language", "ko-KR").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, ko.statusCode());
        assertTrue(ko.body().contains("메서드 명명"));

        HttpResponse<String> rulesSearchKo = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/search?ps=1"))
                .header("Accept-Language", "ko-KR").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, rulesSearchKo.statusCode());
        assertTrue(rulesSearchKo.body().contains("메서드 명명"));

        HttpResponse<String> rulesSearchEn = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/search?ps=1"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, rulesSearchEn.statusCode());
        assertTrue(rulesSearchEn.body().contains("Method names"));
        assertFalse(rulesSearchEn.body().contains("메서드 명명"));

        HttpResponse<String> rulesSearchUnauth = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/search?ps=1&auth=required"))
                .header("Accept-Language", "ko-KR").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(401, rulesSearchUnauth.statusCode());
        assertTrue(rulesSearchUnauth.body().contains("Authentication is required"));

        HttpResponse<String> warnKo = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/ce/analysis_status?component=demo"))
                .header("Accept-Language", "ko-KR").GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, warnKo.statusCode());
        assertTrue(warnKo.body().contains("9개 파일에 대한 blame 정보가 누락되었습니다."));
        assertTrue(warnKo.body().contains(">문서</a>"));

        HttpResponse<String> warnEn = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/ce/analysis_status?component=demo"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, warnEn.statusCode());
        assertTrue(warnEn.body().contains("Missing blame information for 9 files."));

        HttpResponse<String> passthrough = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/system/status"))
                .GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, passthrough.statusCode());
        assertTrue(passthrough.body().contains("\"status\":\"UP\""));
    }
}
