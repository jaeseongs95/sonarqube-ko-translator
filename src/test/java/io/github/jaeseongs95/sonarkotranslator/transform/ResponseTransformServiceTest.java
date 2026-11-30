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
                    new DashboardsPayloadTransformer(mapper)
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
                "/api/v2/dashboards/**"
        );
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
}
