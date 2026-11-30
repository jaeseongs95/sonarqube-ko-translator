package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.SectionKey;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class HotspotsPayloadTransformer implements ApiPayloadTransformer {

    private static final Map<String, String> FIELD_TO_SECTION = Map.of(
            "riskDescription", "root_cause",
            "vulnerabilityDescription", "assess_the_problem",
            "fixRecommendations", "how_to_fix"
    );

    @Override
    public List<String> routePaths() {
        return List.of("/api/hotspots/show");
    }

    @Override
    public boolean supports(String path) {
        return "/api/hotspots/show".equals(path);
    }

    @Override
    public boolean transform(JsonNode root, CacheSnapshot snap) {
        if (!(root instanceof ObjectNode obj) || !(obj.get("rule") instanceof ObjectNode rule)) {
            return false;
        }
        String rk = rule.path("key").asString(null);
        if (rk == null) {
            return false;
        }
        boolean changed = RuleNodeSupport.translateRuleName(rule, snap);
        for (Map.Entry<String, String> entry : FIELD_TO_SECTION.entrySet()) {
            if (rule.has(entry.getKey())) {
                String ko = snap.ruleSections().get(new SectionKey(rk, entry.getValue(), ""));
                if (ko != null) {
                    rule.put(entry.getKey(), ko);
                    changed = true;
                }
            }
        }
        return changed;
    }
}
