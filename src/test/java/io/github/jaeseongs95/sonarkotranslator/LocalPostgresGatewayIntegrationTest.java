package io.github.jaeseongs95.sonarkotranslator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import io.github.jaeseongs95.sonarkotranslator.dom.HtmlRuleDomService;
import io.github.jaeseongs95.sonarkotranslator.dom.SegmentItem;
import io.github.jaeseongs95.sonarkotranslator.seed.IssueTranslationService;
import io.github.jaeseongs95.sonarkotranslator.seed.RuleSegmentService;
import io.github.jaeseongs95.sonarkotranslator.seed.SeedArchiveService;
import io.github.jaeseongs95.sonarkotranslator.seed.UiTranslationImportService;
import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import io.github.jaeseongs95.sonarkotranslator.sync.IssueTemplateCompiler;
import io.github.jaeseongs95.sonarkotranslator.sync.IssueTemplateSpec;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@EnabledIfEnvironmentVariable(named = "TEST_DB_URL", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class LocalPostgresGatewayIntegrationTest {

    private static HttpServer mockUpstream;
    private static int mockPort;

    private static synchronized int ensureMockUpstream() throws Exception {
        if (mockUpstream == null) {
            mockUpstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            mockUpstream.createContext("/api/rules/show", exchange -> {
                String json = """
                        {
                          "rule": {
                            "key": "java:S100",
                            "name": "Method names should comply with a naming convention",
                            "descriptionSections": [
                              {
                                "key": "how_to_fix",
                                "content": "<p>Use <code>camelCase</code> for methods.</p><pre><code>// Noncompliant\\nint Bad_Name() { return 1; }</code></pre>"
                              }
                            ]
                          }
                        }
                        """;
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            mockUpstream.createContext("/api/rules/search", exchange -> {
                String query = exchange.getRequestURI().getRawQuery();
                if (query != null && query.contains("auth=required")) {
                    byte[] unauthorized = "{\"errors\":[{\"msg\":\"Authentication is required\"}]}"
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(401, unauthorized.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(unauthorized);
                    }
                    return;
                }
                String json = """
                        {
                          "total": 1,
                          "rules": [
                            {
                              "key": "java:S100",
                              "name": "Method names should comply with a naming convention",
                              "descriptionSections": [
                                {
                                  "key": "how_to_fix",
                                  "content": "<p>Use <code>camelCase</code> for methods.</p><pre><code>// Noncompliant\\nint Bad_Name() { return 1; }</code></pre>"
                                }
                              ]
                            }
                          ]
                        }
                        """;
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            mockUpstream.createContext("/api/v2/dashboards", exchange -> {
                String json = """
                        {
                          "dashboards": [
                            {
                              "key": "project-health",
                              "name": "Project Health",
                              "description": "Overall project health metrics"
                            }
                          ]
                        }
                        """;
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            mockUpstream.createContext("/api/issues/search", exchange -> {
                String json = """
                        {
                          "rules":[{"key":"java:S100","name":"Method names should comply with a naming convention"}],
                          "issues":[{
                            "rule":"java:S100",
                            "message":"Rename \\"Bad_Name\\" to match convention.",
                            "messageFormattings":[{"start":8,"end":16,"type":"CODE"}]
                          }]
                        }""";
                byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            mockUpstream.createContext("/api/system/status", exchange -> {
                byte[] bytes = "{\"status\":\"UP\",\"version\":\"26.11\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            mockUpstream.createContext("/api/l10n/index", exchange -> {
                String query = exchange.getRequestURI().getRawQuery();
                if (query != null && query.contains("ts=")) {
                    exchange.sendResponseHeaders(304, -1);
                    exchange.close();
                    return;
                }
                byte[] bytes = """
                        {"effectiveLocale":"en","messages":{"core.ok":"OK","untranslated.key":"English only"}}
                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            mockUpstream.start();
            mockPort = mockUpstream.getAddress().getPort();
        }
        return mockPort;
    }

    @DynamicPropertySource
    static void registerProps(DynamicPropertyRegistry registry) throws Exception {
        int port = ensureMockUpstream();
        registry.add("spring.datasource.url", () -> System.getenv("TEST_DB_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("TEST_DB_USER"));
        registry.add("spring.datasource.password", () -> System.getenv("TEST_DB_PASSWORD"));
        registry.add("sonar.l10n.upstream-url", () -> "http://127.0.0.1:" + port);
        registry.add("sonar.l10n.api-url", () -> "http://127.0.0.1:" + port);
        registry.add("sonar.l10n.reload-interval-ms", () -> "600000");
    }

    @AfterAll
    static void stopMockServer() {
        if (mockUpstream != null) {
            mockUpstream.stop(0);
            mockUpstream = null;
        }
    }

    @LocalServerPort
    private int serverPort;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private UiTranslationImportService uiImportService;

    @Autowired
    private RuleSegmentService ruleSegmentService;

    @Autowired
    private SeedArchiveService seedArchiveService;

    @Autowired
    private IssueTranslationService issueTranslationService;

    @Autowired
    private IssueTemplateCompiler templateCompiler;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void fullLocalPostgresAndGatewayRoundTrip(@TempDir Path tempDir) throws Exception {
        Integer triggerCount = jdbc.sql("""
                SELECT COUNT(*)
                  FROM information_schema.triggers
                 WHERE trigger_schema = 'public'
                """).query(Integer.class).single();
        assertEquals(0, triggerCount, "Database must not define any triggers");

        jdbc.sql("DELETE FROM ui_l10n_ko").update();
        jdbc.sql("DELETE FROM rule_l10n_ko").update();
        jdbc.sql("DELETE FROM issue_msg_ko").update();
        jdbc.sql("DELETE FROM issue_msg_template_ko").update();

        IssueTemplateSpec tplSpec = templateCompiler.compile("java:S100", "Rename \"%s\" to match convention.");
        String tplHash = HashUtils.sha256(tplSpec.srcTemplate());
        jdbc.sql("""
                INSERT INTO issue_msg_template_ko (rule_key, template_sha256, src_template, match_regex, priority, status, sonar_version)
                VALUES (?, ?, ?, ?, ?, 'PENDING', '26.11.0.134175')
                """)
                .params(tplSpec.ruleKey(), tplHash, tplSpec.srcTemplate(), tplSpec.matchRegex(), tplSpec.priority())
                .update();
        Path issuekoPath = tempDir.resolve("issue_ko.json");
        objectMapper.writeValue(issuekoPath.toFile(), Map.of("tpl:java:S100|" + tplHash, "규칙에 맞도록 \"$1\"의 이름을 변경하세요."));
        assertEquals(1, issueTranslationService.importIssues(issuekoPath));

        String dashNameKey = "dashboard.project-health.name";
        String dashDescKey = "dashboard.project-health.description";
        String settingKey = "property.sonar.scm.disabled.name";
        String coreKey = "core.ok";
        String frontendKey = "fe.only";

        insertUiRow(dashNameKey, "DASHBOARD", "Project Health");
        insertUiRow(dashDescKey, "DASHBOARD", "Overall project health metrics");
        insertUiRow(settingKey, "SETTING", "Disable the SCM Sensor");
        insertUiRow(coreKey, "UI_CORE", "OK");
        insertUiRow(frontendKey, "UI_FRONTEND", "Frontend");

        String ruleNameSrc = "Method names should comply with a naming convention";
        String ruleHtmlSrc = "<p>Use <code>camelCase</code> for methods.</p><pre><code>// Noncompliant\nint Bad_Name() { return 1; }</code></pre>";
        insertRuleRow("java:S100", "__name__", "", "java", ruleNameSrc);
        insertRuleRow("java:S100", "how_to_fix", "", "java", ruleHtmlSrc);

        Path uiPatchPath = tempDir.resolve("ui_patch.json");
        objectMapper.writeValue(uiPatchPath.toFile(), Map.of(
                dashNameKey, "프로젝트 상태",
                dashDescKey, "전체 프로젝트 상태 지표",
                settingKey, "SCM 센서 비활성화",
                coreKey, "확인",
                frontendKey, "프론트엔드"
        ));
        uiImportService.importUi(uiPatchPath);

        Path extractedGz = tempDir.resolve("segments.jsonl.gz");
        ruleSegmentService.extractRules(extractedGz);

        List<SegmentItem> segments = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(extractedGz)), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                JsonNode node = objectMapper.readTree(line);
                segments.add(new SegmentItem(node.get("id").asString(), node.get("k").asString(), node.get("t").asString()));
            }
        }
        assertTrue(segments.size() >= 3, "Expected title, body, and comment segments");

        Map<String, String> koSegments = new LinkedHashMap<>();
        for (SegmentItem seg : segments) {
            switch (seg.kind()) {
                case "title" -> koSegments.put(seg.id(), "메서드 이름은 명명 규칙을 준수해야 합니다");
                case "body" -> koSegments.put(seg.id(), "메서드에는 `camelCase`을(를) 사용하세요.");
                case "comment" -> koSegments.put(seg.id(), seg.text().replace("Noncompliant", "비준수"));
            }
        }

        Path translatedGz = tempDir.resolve("translated.json.gz");
        try (OutputStream os = new GZIPOutputStream(Files.newOutputStream(translatedGz))) {
            os.write(objectMapper.writeValueAsBytes(koSegments));
        }
        ruleSegmentService.reconstructRules(translatedGz);

        String storedKoHtml = jdbc.sql("""
                SELECT ko_text
                  FROM rule_l10n_ko
                 WHERE rule_key = 'java:S100' AND section_key = 'how_to_fix'
                """).query(String.class).single();
        assertTrue(storedKoHtml.contains("<code>camelCase</code>"), "Code tag must stay intact: " + storedKoHtml);
        assertTrue(storedKoHtml.contains("// 비준수"), "Code comment must be translated: " + storedKoHtml);
        assertTrue(storedKoHtml.contains("사용하세요."), "Prose must be translated: " + storedKoHtml);

        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> reloadRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/_l10n/reload"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, reloadRes.statusCode());
        JsonNode reloadJson = objectMapper.readTree(reloadRes.body());
        assertTrue(reloadJson.get("reloaded").asBoolean());
        assertEquals(1, reloadJson.get("ruleNames").asInt());
        assertEquals(1, reloadJson.get("ruleSections").asInt());
        assertEquals(2, reloadJson.get("dashboards").asInt());
        assertEquals(3, reloadJson.get("uiMessages").asInt());
        assertEquals(1, reloadJson.get("issueTemplates").asInt());

        HttpResponse<String> koRuleRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/show?rule=java:S100"))
                .header("Accept-Language", "ko-KR,ko;q=0.9")
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, koRuleRes.statusCode());
        JsonNode koRuleJson = objectMapper.readTree(koRuleRes.body()).get("rule");
        assertEquals("메서드 이름은 명명 규칙을 준수해야 합니다", koRuleJson.get("name").asString());
        String liveContent = koRuleJson.get("descriptionSections").get(0).get("content").asString();
        assertTrue(liveContent.contains("// 비준수"));
        assertTrue(liveContent.contains("<code>camelCase</code>"));

        HttpResponse<String> enRuleRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/show?rule=java:S100"))
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, enRuleRes.statusCode());
        JsonNode enRuleJson = objectMapper.readTree(enRuleRes.body()).get("rule");
        assertEquals(ruleNameSrc, enRuleJson.get("name").asString());
        assertFalse(enRuleRes.body().contains("비준수"));

        HttpResponse<String> koRulesSearchRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/search?ps=1"))
                .header("Accept-Language", "ko-KR,ko;q=0.9")
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, koRulesSearchRes.statusCode());
        JsonNode koRulesSearchItem = objectMapper.readTree(koRulesSearchRes.body()).get("rules").get(0);
        assertEquals("메서드 이름은 명명 규칙을 준수해야 합니다", koRulesSearchItem.get("name").asString());
        assertTrue(koRulesSearchItem.get("descriptionSections").get(0).get("content").asString().contains("// 비준수"));

        HttpResponse<String> enRulesSearchRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/search?ps=1"))
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, enRulesSearchRes.statusCode());
        JsonNode enRulesSearchItem = objectMapper.readTree(enRulesSearchRes.body()).get("rules").get(0);
        assertEquals(ruleNameSrc, enRulesSearchItem.get("name").asString());
        assertFalse(enRulesSearchRes.body().contains("비준수"));

        HttpResponse<String> unauthRulesSearchRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/rules/search?ps=1&auth=required"))
                .header("Accept-Language", "ko-KR,ko;q=0.9")
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(401, unauthRulesSearchRes.statusCode());
        assertTrue(unauthRulesSearchRes.headers().firstValue("Content-Type").orElse("").contains("application/json"));
        assertEquals("{\"errors\":[{\"msg\":\"Authentication is required\"}]}", unauthRulesSearchRes.body());
        assertEquals(
                String.valueOf("{\"errors\":[{\"msg\":\"Authentication is required\"}]}".getBytes(StandardCharsets.UTF_8).length),
                unauthRulesSearchRes.headers().firstValue("Content-Length").orElse("")
        );

        HttpResponse<String> dashRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/v2/dashboards"))
                .header("Accept-Language", "ko")
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, dashRes.statusCode());
        JsonNode dashNode = objectMapper.readTree(dashRes.body()).get("dashboards").get(0);
        assertEquals("프로젝트 상태", dashNode.get("name").asString());
        assertEquals("전체 프로젝트 상태 지표", dashNode.get("description").asString());

        HttpResponse<String> statusRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/system/status"))
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, statusRes.statusCode());
        assertTrue(statusRes.body().contains("\"status\":\"UP\""));

        HttpResponse<String> issuesKoRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/issues/search?projects=demo"))
                .header("Accept-Language", "ko-KR")
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, issuesKoRes.statusCode());
        JsonNode issuesRoot = objectMapper.readTree(issuesKoRes.body());
        assertEquals("규칙에 맞도록 \"Bad_Name\"의 이름을 변경하세요.",
                issuesRoot.get("issues").get(0).get("message").asString());

        HttpResponse<String> l10nKoRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/l10n/index?locale=ko-KR&ts=2099-01-01T00:00:00%2B0000"))
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, l10nKoRes.statusCode());
        JsonNode l10nKoJson = objectMapper.readTree(l10nKoRes.body());
        assertEquals("ko", l10nKoJson.get("effectiveLocale").asString());
        assertEquals("확인", l10nKoJson.get("messages").get("core.ok").asString());
        assertEquals("프론트엔드", l10nKoJson.get("messages").get("fe.only").asString());
        assertEquals("SCM 센서 비활성화", l10nKoJson.get("messages").get(settingKey).asString());
        assertEquals("English only", l10nKoJson.get("messages").get("untranslated.key").asString());

        HttpResponse<String> l10nEnRes = http.send(HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + serverPort + "/api/l10n/index?locale=en"))
                .header("Accept-Language", "ko-KR")
                .GET()
                .build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, l10nEnRes.statusCode());
        JsonNode l10nEnJson = objectMapper.readTree(l10nEnRes.body());
        assertEquals("en", l10nEnJson.get("effectiveLocale").asString());
        assertEquals("OK", l10nEnJson.get("messages").get("core.ok").asString());

        Path seedDir = tempDir.resolve("seed");
        seedArchiveService.exportSeed(seedDir);
        assertTrue(Files.exists(seedDir.resolve("ui_l10n_ko.jsonl.gz")));
        assertTrue(Files.exists(seedDir.resolve("rule_l10n_ko.jsonl.gz")));
        assertTrue(Files.exists(seedDir.resolve("issue_msg_template_ko.jsonl.gz")));

        jdbc.sql("DELETE FROM ui_l10n_ko").update();
        jdbc.sql("DELETE FROM rule_l10n_ko").update();
        jdbc.sql("DELETE FROM issue_msg_template_ko").update();
        // Legacy v1.x/v2.0.0 non-linear row must be pruned automatically by import-seed
        jdbc.sql("""
                INSERT INTO issue_msg_template_ko (rule_key, template_sha256, src_template, match_regex, ko_template, priority, status, sonar_version)
                VALUES ('java:LEGACY', ?, 'Legacy {0}{1}', '^Legacy (.+?)(.+?)$', '구버전 $1$2', 90, 'TRANSLATED', '26.11.0.134175')
                """)
                .param(HashUtils.sha256("Legacy {0}{1}"))
                .update();
        seedArchiveService.importSeed(seedDir);

        Integer uiRestored = jdbc.sql("SELECT COUNT(*) FROM ui_l10n_ko WHERE status = 'TRANSLATED'").query(Integer.class).single();
        Integer ruleRestored = jdbc.sql("SELECT COUNT(*) FROM rule_l10n_ko WHERE status = 'TRANSLATED'").query(Integer.class).single();
        Integer tplRestored = jdbc.sql("SELECT COUNT(*) FROM issue_msg_template_ko WHERE status = 'TRANSLATED'").query(Integer.class).single();
        Integer legacyRemaining = jdbc.sql("SELECT COUNT(*) FROM issue_msg_template_ko WHERE rule_key = 'java:LEGACY'").query(Integer.class).single();
        assertEquals(5, uiRestored);
        assertEquals(2, ruleRestored);
        assertEquals(1, tplRestored);
        assertEquals(0, legacyRemaining);
        assertNotNull(HtmlRuleDomService.segmentId("title", ruleNameSrc));
    }

    private void insertUiRow(String msgKey, String sourceType, String srcText) {
        jdbc.sql("""
                INSERT INTO ui_l10n_ko (msg_key, source_type, category, src_sha256, src_text, status, sonar_version)
                VALUES (?, ?, '', ?, ?, 'PENDING', '26.11.0.134175')
                """)
                .params(msgKey, sourceType, HashUtils.sha256(srcText), srcText)
                .update();
    }

    private void insertRuleRow(String ruleKey, String sectionKey, String contextKey, String language, String srcText) {
        jdbc.sql("""
                INSERT INTO rule_l10n_ko (rule_key, section_key, context_key, language, src_sha256, src_text, status, sonar_version)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING', '26.11.0.134175')
                """)
                .params(ruleKey, sectionKey, contextKey, language, HashUtils.sha256(srcText), srcText)
                .update();
    }
}
