package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.SectionKey;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class HotspotsPayloadTransformer implements ApiPayloadTransformer {

    private static final Map<String, String> FIELD_TO_SECTION = Map.of(
            "riskDescription", "root_cause",
            "vulnerabilityDescription", "assess_the_problem",
            "fixRecommendations", "how_to_fix"
    );

    private final IssueMessageTranslator issueTranslator;

    public HotspotsPayloadTransformer(IssueMessageTranslator issueTranslator) {
        this.issueTranslator = issueTranslator;
    }

    @Override
    public List<String> routePaths() {
        return List.of("/api/hotspots/show", "/api/hotspots/search");
    }

    @Override
    public boolean supports(String path) {
        return "/api/hotspots/show".equals(path) || "/api/hotspots/search".equals(path);
    }

    @Override
    public boolean transform(JsonNode root, CacheSnapshot snap) {
        if (!(root instanceof ObjectNode obj)) {
            return false;
        }
        boolean changed = false;
        if (obj.get("rule") instanceof ObjectNode rule) {
            String rk = rule.path("key").asString(null);
            if (rk != null) {
                changed |= translateHotspotRule(rule, rk, snap);
                changed |= issueTranslator.applyMessageField(obj, "message", "messageFormattings", rk, snap);
                changed |= issueTranslator.translateFlows(obj, rk, snap);
            }
        }
        if (obj.get("hotspots") instanceof ArrayNode hotspots) {
            for (JsonNode n : hotspots) {
                if (n instanceof ObjectNode hotspotObj) {
                    String rk = hotspotObj.path("ruleKey").asString(null);
                    changed |= issueTranslator.applyMessageField(hotspotObj, "message", "messageFormattings", rk, snap);
                }
            }
        }
        return changed;
    }

    private static boolean translateHotspotRule(ObjectNode rule, String rk, CacheSnapshot snap) {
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
