package io.github.jaeseongs95.sonarkotranslator.transform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.CompiledIssueTemplate;
import io.github.jaeseongs95.sonarkotranslator.cache.IssueMsgKey;
import io.github.jaeseongs95.sonarkotranslator.cache.L10nCacheReader;
import io.github.jaeseongs95.sonarkotranslator.cache.SectionKey;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ResponseTransformServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final L10nCacheReader cacheReader = mock(L10nCacheReader.class);
    private final IssueMessageTranslator issueTranslator = new IssueMessageTranslator();
    private final ResponseTransformService service = new ResponseTransformService(
            cacheReader,
            mapper,
            List.of(
                    new RulesPayloadTransformer(),
                    new IssuesPayloadTransformer(issueTranslator),
                    new HotspotsPayloadTransformer(issueTranslator),
                    new DashboardsPayloadTransformer(mapper),
                    new AnalysisWarningsPayloadTransformer(issueTranslator),
                    new L10nIndexPayloadTransformer()
            )
    );

    @Test
    void exposesAllConfiguredRoutePathsFromTransformers() {
        assertThat(service.supportedRoutePaths()).containsExactlyInAnyOrder(
                "/api/rules/show",
                "/api/rules/search",
                "/api/issues/search",
                "/api/issues/list",
                "/api/hotspots/show",
                "/api/hotspots/search",
                "/api/v2/dashboards",
                "/api/v2/dashboards/**",
                "/api/ce/analysis_status",
                "/api/ce/task",
                "/api/ce/component",
                "/api/ce/activity"
        );
        assertThat(service.localeParamRoutePaths()).containsExactly("/api/l10n/index");
    }

    @Test
    void transformsRuleAndBuiltinDashboardJson() throws Exception {
        CacheSnapshot snap = new CacheSnapshot(
                Map.of("php:S2014", "정적 컨텍스트에서는 \"$this\"를 사용하지 않아야 합니다"),
                Map.of(
                        new SectionKey("php:S2014", "root_cause", ""), "<p>번역된 원인 설명</p>",
                        new SectionKey("php:S2014", "default", ""), "<p>기본 HTML 설명</p>",
                        new SectionKey("php:S2014", "how_to_fix", "spring"), "<p>Spring 컨텍스트 수정</p>",
                        new SectionKey("java:S100", "assess_the_problem", ""), "<p>문제 평가</p>",
                        new SectionKey("java:S100", "how_to_fix", ""), "<p>해결 권고</p>"
                ),
                Map.of(
                        "dashboard.project-health.name", "프로젝트 상태 대시보드",
                        "dashboard.project-health.description", "메인 브랜치 상태를 한눈에 확인합니다.",
                        "dashboard.project-health.section.sec-1.name", "보안 스냅샷",
                        "dashboard.project-health.section.sec-1.description", "보안 세부 설명"
                ),
                OffsetDateTime.now()
        );

        String ruleJson = """
                {
                  "rule": {
                    "key": "php:S2014",
                    "name": "\\"$this\\" should not be used in a static context",
                    "htmlDesc": "<p>Legacy</p>",
                    "descriptionSections": [
                      {"key": "root_cause", "content": "<p>Original</p>", "context": {"key": "other"}},
                      {"key": "how_to_fix", "content": "<p>Original Spring</p>", "context": {"key": "spring"}}
                    ]
                  }
                }""";
        JsonNode ruleRoot = mapper.readTree(ruleJson);
        assertThat(service.transformNode("/api/rules/show", ruleRoot, snap)).isTrue();
        assertThat(ruleRoot.path("rule").path("name").asString())
                .isEqualTo("정적 컨텍스트에서는 \"$this\"를 사용하지 않아야 합니다");
        assertThat(ruleRoot.path("rule").path("htmlDesc").asString()).isEqualTo("<p>기본 HTML 설명</p>");
        assertThat(ruleRoot.path("rule").path("descriptionSections").get(0).path("content").asString())
                .isEqualTo("<p>번역된 원인 설명</p>");
        assertThat(ruleRoot.path("rule").path("descriptionSections").get(1).path("content").asString())
                .isEqualTo("<p>Spring 컨텍스트 수정</p>");

        String dashJson = """
                {
                  "key": "project-health",
                  "name": "Project health dashboard",
                  "description": "See health",
                  "layout": "{\\"version\\":0,\\"children\\":[{\\"key\\":\\"sec-1\\",\\"name\\":\\"Security snapshot\\",\\"description\\":\\"Old\\"},{\\"name\\":\\"NoKey\\"}]}"
                }""";
        JsonNode dashRoot = mapper.readTree(dashJson);
        assertThat(service.transformNode("/api/v2/dashboards", dashRoot, snap)).isTrue();
        assertThat(dashRoot.path("name").asString()).isEqualTo("프로젝트 상태 대시보드");
        assertThat(dashRoot.path("description").asString()).isEqualTo("메인 브랜치 상태를 한눈에 확인합니다.");
        JsonNode layout = mapper.readTree(dashRoot.path("layout").asString());
        assertThat(layout.path("children").get(0).path("name").asString()).isEqualTo("보안 스냅샷");
        assertThat(layout.path("children").get(0).path("description").asString()).isEqualTo("보안 세부 설명");
    }

    @Test
    void transformsRulesSearchIssuesHotspotsAndDashboardLists() throws Exception {
        CacheSnapshot snap = new CacheSnapshot(
                Map.of("java:S100", "규칙 이름"),
                Map.of(
                        new SectionKey("java:S100", "root_cause", ""), "<p>원인</p>",
                        new SectionKey("java:S100", "assess_the_problem", ""), "<p>평가</p>",
                        new SectionKey("java:S100", "how_to_fix", ""), "<p>권고</p>"
                ),
                Map.of("dashboard.sec.name", "보안"),
                Map.of(),
                Map.of(
                        new IssueMsgKey("java:S100", "Make this MessageDigest a local variable."),
                        "이 MessageDigest를 지역 변수로 만드세요.",
                        new IssueMsgKey("java:S100", "Secondary detail here."),
                        "보조 위치 상세 안내입니다."
                ),
                Map.of(
                        "java:S2077", List.of(
                                new CompiledIssueTemplate(
                                        "java:S2077",
                                        Pattern.compile("^Make sure using a dynamically formatted SQL query is safe here\\.$"),
                                        "여기서는 동적으로 포맷된 SQL 쿼리를 사용하는 것이 안전한지 확인하세요.",
                                        50
                                )
                        )
                ),
                OffsetDateTime.now()
        );

        JsonNode rulesSearch = mapper.readTree("{\"rules\":[{\"key\":\"java:S100\",\"name\":\"orig\"}]}");
        assertThat(service.transformNode("/api/rules/search", rulesSearch, snap)).isTrue();
        assertThat(rulesSearch.path("rules").get(0).path("name").asString()).isEqualTo("규칙 이름");

        JsonNode issuesSearch = mapper.readTree("""
                {
                  "rules":[{"key":"java:S100","name":"orig"}],
                  "issues":[{
                    "rule":"java:S100",
                    "message":"Make this MessageDigest a local variable.",
                    "messageFormattings":[{"start":10,"end":23,"type":"CODE"}],
                    "flows":[{"locations":[{"msg":"Secondary detail here.","msgFormattings":[]}]}]
                  }]
                }""");
        assertThat(service.transformNode("/api/issues/search", issuesSearch, snap)).isTrue();
        assertThat(issuesSearch.path("rules").get(0).path("name").asString()).isEqualTo("규칙 이름");
        assertThat(issuesSearch.path("issues").get(0).path("message").asString())
                .isEqualTo("이 MessageDigest를 지역 변수로 만드세요.");
        assertThat(issuesSearch.path("issues").get(0).path("flows").get(0).path("locations").get(0).path("msg").asString())
                .isEqualTo("보조 위치 상세 안내입니다.");

        JsonNode issuesList = mapper.readTree("{\"issues\":[{\"rule\":\"java:S2077\",\"message\":\"Make sure using a dynamically formatted SQL query is safe here.\"}]}");
        assertThat(service.transformNode("/api/issues/list", issuesList, snap)).isTrue();
        assertThat(issuesList.path("issues").get(0).path("message").asString())
                .isEqualTo("여기서는 동적으로 포맷된 SQL 쿼리를 사용하는 것이 안전한지 확인하세요.");

        JsonNode hotspot = mapper.readTree("""
                {
                  "rule": {
                    "key": "java:S100",
                    "name": "orig",
                    "riskDescription": "r",
                    "vulnerabilityDescription": "v",
                    "fixRecommendations": "f"
                  },
                  "message": "Make this MessageDigest a local variable.",
                  "flows": [{"locations": [{"msg": "Secondary detail here."}]}]
                }""");
        assertThat(service.transformNode("/api/hotspots/show", hotspot, snap)).isTrue();
        assertThat(hotspot.path("rule").path("riskDescription").asString()).isEqualTo("<p>원인</p>");
        assertThat(hotspot.path("rule").path("vulnerabilityDescription").asString()).isEqualTo("<p>평가</p>");
        assertThat(hotspot.path("rule").path("fixRecommendations").asString()).isEqualTo("<p>권고</p>");
        assertThat(hotspot.path("message").asString()).isEqualTo("이 MessageDigest를 지역 변수로 만드세요.");

        JsonNode hotspotSearch = mapper.readTree("""
                {"hotspots":[{"ruleKey":"java:S2077","message":"Make sure using a dynamically formatted SQL query is safe here."}]}""");
        assertThat(service.transformNode("/api/hotspots/search", hotspotSearch, snap)).isTrue();
        assertThat(hotspotSearch.path("hotspots").get(0).path("message").asString())
                .isEqualTo("여기서는 동적으로 포맷된 SQL 쿼리를 사용하는 것이 안전한지 확인하세요.");

        JsonNode dashList = mapper.readTree("{\"builtInDashboards\":[{\"key\":\"sec\",\"name\":\"Sec\"}]}");
        assertThat(service.transformNode("/api/v2/dashboards/built-in", dashList, snap)).isTrue();
        assertThat(dashList.path("builtInDashboards").get(0).path("name").asString()).isEqualTo("보안");

        JsonNode dashArray = mapper.readTree("[{\"key\":\"sec\",\"name\":\"Sec\"}]");
        assertThat(service.transformNode("/api/v2/dashboards", dashArray, snap)).isTrue();
        assertThat(dashArray.get(0).path("name").asString()).isEqualTo("보안");

        // Negative / missing key / invalid layout / non-object branches
        assertThat(service.transformNode("/api/rules/show", mapper.readTree("{}"), snap)).isFalse();
        assertThat(service.transformNode("/api/rules/show", mapper.readTree("{\"rule\":{}}"), snap)).isFalse();
        assertThat(service.transformNode("/api/rules/show", mapper.readTree("{\"rule\":{\"key\":\"unknown\",\"name\":\"x\"}}"), snap)).isFalse();
        assertThat(service.transformNode("/api/rules/show", mapper.readTree("{\"rule\":{\"key\":\"unknown\",\"descriptionSections\":[{\"key\":\"none\"}]}}"), snap)).isFalse();
        assertThat(service.transformNode("/api/rules/search", mapper.readTree("{}"), snap)).isFalse();
        assertThat(service.transformNode("/api/rules/search", mapper.readTree("{\"rules\":[{\"key\":\"unknown\"}]}"), snap)).isFalse();
        assertThat(service.transformNode("/api/issues/search", mapper.readTree("{}"), snap)).isFalse();
        assertThat(service.transformNode("/api/issues/search", mapper.readTree("{\"rules\":[{\"key\":\"unknown\"}]}"), snap)).isFalse();
        assertThat(service.transformNode("/api/hotspots/show", mapper.readTree("{}"), snap)).isFalse();
        assertThat(service.transformNode("/api/hotspots/show", mapper.readTree("{\"rule\":{}}"), snap)).isFalse();
        assertThat(service.transformNode("/api/hotspots/show", mapper.readTree("{\"rule\":{\"key\":\"unknown\",\"riskDescription\":\"a\"}}"), snap)).isFalse();
        assertThat(service.transformNode("/api/v2/dashboards", mapper.readTree("{\"key\":\"d\",\"layout\":\"not-json\"}"), snap)).isFalse();
        assertThat(service.transformNode("/api/v2/dashboards", mapper.readTree("{\"dashboards\":[{\"key\":\"sec\",\"name\":\"S\",\"layout\":\"{\\\"children\\\":[{\\\"key\\\":\\\"missing\\\"}]}\"}]}"), snap)).isTrue();
        assertThat(service.transformNode("/api/v2/dashboards", mapper.readTree("\"primitive\""), snap)).isFalse();

        JsonNode arrayRoot = mapper.readTree("[]");
        assertThat(service.transformNode("/api/rules/show", arrayRoot, snap)).isFalse();
        assertThat(service.transformNode("/api/rules/search", arrayRoot, snap)).isFalse();
        assertThat(service.transformNode("/api/issues/search", arrayRoot, snap)).isFalse();
        assertThat(service.transformNode("/api/hotspots/show", arrayRoot, snap)).isFalse();
        assertThat(service.transformNode(null, arrayRoot, snap)).isFalse();

        assertThat(service.transformNode("/api/rules/search", mapper.readTree("{\"rules\":[123]}"), snap)).isFalse();
        assertThat(service.transformNode("/api/issues/search", mapper.readTree("{\"rules\":[123, {}]}"), snap)).isFalse();
        assertThat(service.transformNode("/api/rules/show", mapper.readTree("{\"rule\":{\"key\":\"unknown\",\"htmlDesc\":\"<p>x</p>\",\"descriptionSections\":[123]}}"), snap)).isFalse();
        assertThat(service.transformNode("/api/v2/dashboards", mapper.readTree("{\"dashboards\":[123, {}]}"), snap)).isFalse();
        assertThat(service.transformNode("/api/v2/dashboards", mapper.readTree("[123]"), snap)).isFalse();
        assertThat(service.transformNode("/api/v2/dashboards", mapper.readTree("{\"key\":\"d\",\"layout\":123}"), snap)).isFalse();
        assertThat(service.transformNode("/api/v2/dashboards", mapper.readTree("{\"key\":\"d\",\"layout\":\"[]\"}"), snap)).isFalse();
        assertThat(service.transformNode("/api/v2/dashboards", mapper.readTree("{\"key\":\"d\",\"layout\":\"{\\\"children\\\":123}\"}"), snap)).isFalse();
        assertThat(service.transformNode("/api/v2/dashboards", mapper.readTree("{\"key\":\"d\",\"layout\":\"{\\\"children\\\":[123]}\"}"), snap)).isFalse();
    }

    @Test
    void handlesBlankEmptySnapshotInvalidJsonAndRequestWrapperFailOpen() {
        ServerRequest req = mock(ServerRequest.class);
        ServerResponse resp = mock(ServerResponse.class);
        when(req.path()).thenReturn("/api/rules/show");

        assertThat(service.transform(req, resp, null)).isNull();
        assertThat(service.transform(req, "   ")).isEqualTo("   ");

        when(cacheReader.snapshot()).thenReturn(CacheSnapshot.EMPTY);
        assertThat(service.transform(req, "{\"a\":1}")).isEqualTo("{\"a\":1}");

        CacheSnapshot sectionsOnly = new CacheSnapshot(Map.of(), Map.of(new SectionKey("java:S1", "default", ""), "<p>ko</p>"), Map.of(), OffsetDateTime.now());
        when(cacheReader.snapshot()).thenReturn(sectionsOnly);
        assertThat(service.transform(req, "{\"rule\":{\"key\":\"java:S1\",\"htmlDesc\":\"<p>en</p>\"}}")).contains("<p>ko</p>");

        CacheSnapshot dashboardsOnly = new CacheSnapshot(Map.of(), Map.of(), Map.of("dashboard.d1.name", "대시보드"), OffsetDateTime.now());
        when(cacheReader.snapshot()).thenReturn(dashboardsOnly);
        when(req.path()).thenReturn("/api/v2/dashboards");
        assertThat(service.transform(req, "{\"key\":\"d1\",\"name\":\"Dash\"}")).contains("대시보드");

        when(req.path()).thenReturn("/api/rules/show");
        CacheSnapshot populated = new CacheSnapshot(Map.of("java:S100", "한글"), Map.of(), Map.of(), OffsetDateTime.now());
        when(cacheReader.snapshot()).thenReturn(populated);
        assertThat(service.transform(req, "not-valid-json")).isEqualTo("not-valid-json");
        assertThat(service.transform(req, resp, "{\"rule\":{\"key\":\"java:S100\",\"name\":\"en\"}}"))
                .contains("한글");

        when(req.path()).thenReturn("/api/other/endpoint");
        assertThat(service.transform(req, "{\"ok\":true}")).isEqualTo("{\"ok\":true}");
    }

    @Test
    void transformsAnalysisWarningsAcrossAllCeEndpointsWithFailOpen() throws Exception {
        Pattern blamePattern = Pattern.compile(
                "(?s)^\\QMissing blame information for \\E(\\d++)\\Q \\E(.+?)\\Q. This may lead to some features not working correctly. Please check the analysis logs and refer to <a href=\"\\E([^\"]++)\\Q\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>.\\E$");
        Pattern tokenPattern = Pattern.compile(
                "(?s)^\\QThe token used for this analysis will expire on: \\E(.+?)\\R\\QAfter this date, the token can no longer be used to execute the analysis.\\E$");

        CacheSnapshot snap = new CacheSnapshot(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(
                        AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY,
                        List.of(
                                new CompiledIssueTemplate(
                                        AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY,
                                        blamePattern,
                                        "$1개 파일에 대한 blame 정보가 누락되었습니다. <a href=\"$3\" rel=\"noopener noreferrer\" target=\"_blank\">문서</a>를 참조하세요.",
                                        50
                                ),
                                new CompiledIssueTemplate(
                                        AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY,
                                        tokenPattern,
                                        "이 분석에 사용된 토큰은 $1에 만료됩니다.\n해당 날짜 이후에는 이 토큰으로 분석을 실행할 수 없습니다.",
                                        60
                                )
                        )
                ),
                OffsetDateTime.now()
        );

        String blame9 = "Missing blame information for 9 files. This may lead to some features not working correctly. Please check the analysis logs and refer to <a href=\"https://docs.sonarsource.com/scm/\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>.";
        String blame1 = "Missing blame information for 1 file. This may lead to some features not working correctly. Please check the analysis logs and refer to <a href=\"https://docs.sonarsource.com/scm/\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>.";
        String tokenWarn = "The token used for this analysis will expire on: 2026-12-31\nAfter this date, the token can no longer be used to execute the analysis.";

        JsonNode statusJson = mapper.readTree(String.format("""
                {"component":{"key":"p1","warnings":[
                  {"key":"w1","message":%s,"dismissable":false},
                  {"key":"w2","message":"Unmatched warning message","dismissable":true}
                ]}}""", mapper.writeValueAsString(blame9)));
        assertThat(service.transformNode("/api/ce/analysis_status", statusJson, snap)).isTrue();
        assertThat(statusJson.path("component").path("warnings").get(0).path("message").asString())
                .isEqualTo("9개 파일에 대한 blame 정보가 누락되었습니다. <a href=\"https://docs.sonarsource.com/scm/\" rel=\"noopener noreferrer\" target=\"_blank\">문서</a>를 참조하세요.");
        assertThat(statusJson.path("component").path("warnings").get(0).path("key").asString()).isEqualTo("w1");
        assertThat(statusJson.path("component").path("warnings").get(1).path("message").asString())
                .isEqualTo("Unmatched warning message");

        JsonNode taskJson = mapper.readTree(String.format("""
                {"task":{"id":"t1","warningCount":2,"warnings":[%s,"",123],"infoMessages":[%s]}}""",
                mapper.writeValueAsString(blame1),
                mapper.writeValueAsString(tokenWarn)));
        assertThat(service.transformNode("/api/ce/task", taskJson, snap)).isTrue();
        assertThat(taskJson.path("task").path("warnings").get(0).asString())
                .startsWith("1개 파일에 대한 blame 정보가 누락되었습니다.");
        assertThat(taskJson.path("task").path("warningCount").asInt()).isEqualTo(2);
        assertThat(taskJson.path("task").path("infoMessages").get(0).asString())
                .contains("이 분석에 사용된 토큰은 2026-12-31에 만료됩니다.");

        JsonNode componentJson = mapper.readTree(String.format("""
                {"queue":[{"id":"q1","warnings":[%s]}],"current":{"id":"c1","warnings":[%s]}}""",
                mapper.writeValueAsString(blame1),
                mapper.writeValueAsString(blame9)));
        assertThat(service.transformNode("/api/ce/component", componentJson, snap)).isTrue();
        assertThat(componentJson.path("queue").get(0).path("warnings").get(0).asString())
                .startsWith("1개 파일에 대한 blame 정보가 누락되었습니다.");
        assertThat(componentJson.path("current").path("warnings").get(0).asString())
                .startsWith("9개 파일에 대한 blame 정보가 누락되었습니다.");

        JsonNode activityJson = mapper.readTree(String.format("""
                {"tasks":[{"id":"a1","warnings":[%s],"infoMessages":["Unmatched info"]}]}""",
                mapper.writeValueAsString(blame9)));
        assertThat(service.transformNode("/api/ce/activity", activityJson, snap)).isTrue();
        assertThat(activityJson.path("tasks").get(0).path("warnings").get(0).asString())
                .startsWith("9개 파일에 대한 blame 정보가 누락되었습니다.");
        assertThat(activityJson.path("tasks").get(0).path("infoMessages").get(0).asString())
                .isEqualTo("Unmatched info");

        assertThat(service.transformNode("/api/ce/analysis_status", mapper.readTree("[]"), snap)).isFalse();
        assertThat(service.transformNode("/api/ce/task", mapper.readTree("{\"task\":{\"warnings\":[\"Unmatched\"]}}"), snap)).isFalse();
    }

    @Test
    void transformsL10nIndexPayloadAndRespectsFailOpen() throws Exception {
        CacheSnapshot uiOnlySnap = new CacheSnapshot(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(
                        "core.ok", "확인",
                        "fe.only", "프론트엔드",
                        "property.a.name", "설정 A"
                ),
                Map.of(),
                Map.of(),
                OffsetDateTime.now()
        );
        assertThat(uiOnlySnap.isEmpty()).isFalse();

        JsonNode l10nRoot = mapper.readTree("""
                {"effectiveLocale":"en","messages":{"core.ok":"OK","untranslated.key":"English only"}}""");
        assertThat(service.transformNode("/api/l10n/index", l10nRoot, uiOnlySnap)).isTrue();
        assertThat(l10nRoot.path("effectiveLocale").asString()).isEqualTo("ko");
        assertThat(l10nRoot.path("messages").path("core.ok").asString()).isEqualTo("확인");
        assertThat(l10nRoot.path("messages").path("fe.only").asString()).isEqualTo("프론트엔드");
        assertThat(l10nRoot.path("messages").path("property.a.name").asString()).isEqualTo("설정 A");
        assertThat(l10nRoot.path("messages").path("untranslated.key").asString()).isEqualTo("English only");

        assertThat(service.transformNode("/api/l10n/index", l10nRoot, CacheSnapshot.EMPTY)).isFalse();
        assertThat(service.transformNode("/api/l10n/index", mapper.readTree("[]"), uiOnlySnap)).isFalse();
        assertThat(service.transformNode("/api/l10n/index", mapper.readTree("{\"effectiveLocale\":\"en\"}"), uiOnlySnap)).isFalse();
        assertThat(service.transformNode("/api/l10n/index", mapper.readTree("{\"messages\":[]}"), uiOnlySnap)).isFalse();
    }
}
