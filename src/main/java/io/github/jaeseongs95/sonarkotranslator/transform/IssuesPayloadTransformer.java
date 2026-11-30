package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class IssuesPayloadTransformer implements ApiPayloadTransformer {

    @Override
    public List<String> routePaths() {
        return List.of("/api/issues/search");
    }

    @Override
    public boolean supports(String path) {
        return "/api/issues/search".equals(path);
    }

    @Override
    public boolean transform(JsonNode root, CacheSnapshot snap) {
        if (!(root instanceof ObjectNode obj) || !(obj.get("rules") instanceof ArrayNode rules)) {
            return false;
        }
        boolean changed = false;
        for (JsonNode n : rules) {
            if (n instanceof ObjectNode ruleObj && RuleNodeSupport.translateRuleName(ruleObj, snap)) {
                changed = true;
            }
        }
        return changed;
    }
}
