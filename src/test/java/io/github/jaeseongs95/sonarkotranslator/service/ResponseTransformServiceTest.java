package io.github.jaeseongs95.sonarkotranslator.service;

import io.github.jaeseongs95.sonarkotranslator.service.L10nCacheService.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.service.L10nCacheService.SectionKey;
import java.time.OffsetDateTime;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class ResponseTransformServiceTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final ResponseTransformService service = new ResponseTransformService(null, mapper);

    @Test
    void transformsRuleAndBuiltinDashboardJson() throws Exception {
        CacheSnapshot snap = new CacheSnapshot(
                Map.of("php:S2014", "정적 컨텍스트에서는 \"$this\"를 사용하지 않아야 합니다"),
                Map.of(new SectionKey("php:S2014", "root_cause", ""), "<p>번역된 원인 설명</p>"),
                Map.of(
                        "dashboard.project-health.name", "프로젝트 상태 대시보드",
                        "dashboard.project-health.description", "메인 브랜치 상태를 한눈에 확인합니다.",
                        "dashboard.project-health.section.sec-1.name", "보안 스냅샷"
                ),
                OffsetDateTime.now()
        );

        String ruleJson = """
                {
                  "rule": {
                    "key": "php:S2014",
                    "name": "\\"$this\\" should not be used in a static context",
                    "descriptionSections": [
                      {"key": "root_cause", "content": "<p>Original</p>"}
                    ]
                  }
                }""";
        JsonNode ruleRoot = mapper.readTree(ruleJson);
        assertThat(service.transformNode("/api/rules/show", ruleRoot, snap)).isTrue();
        assertThat(ruleRoot.path("rule").path("name").asString())
                .isEqualTo("정적 컨텍스트에서는 \"$this\"를 사용하지 않아야 합니다");
        assertThat(ruleRoot.path("rule").path("descriptionSections").get(0).path("content").asString())
                .isEqualTo("<p>번역된 원인 설명</p>");

        String dashJson = """
                {
                  "key": "project-health",
                  "name": "Project health dashboard",
                  "description": "See health",
                  "layout": "{\\"version\\":0,\\"children\\":[{\\"key\\":\\"sec-1\\",\\"name\\":\\"Security snapshot\\"}]}"
                }""";
        JsonNode dashRoot = mapper.readTree(dashJson);
        assertThat(service.transformNode("/api/v2/dashboards", dashRoot, snap)).isTrue();
        assertThat(dashRoot.path("name").asString()).isEqualTo("프로젝트 상태 대시보드");
        assertThat(dashRoot.path("description").asString()).isEqualTo("메인 브랜치 상태를 한눈에 확인합니다.");
        JsonNode layout = mapper.readTree(dashRoot.path("layout").asString());
        assertThat(layout.path("children").get(0).path("name").asString()).isEqualTo("보안 스냅샷");
    }
}
