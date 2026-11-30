package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.SectionKey;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class RulesPayloadTransformer implements ApiPayloadTransformer {

    @Override
    public List<String> routePaths() {
        return List.of("/api/rules/show", "/api/rules/search");
    }

    @Override
    public boolean supports(String path) {
        return "/api/rules/show".equals(path) || "/api/rules/search".equals(path);
    }

    @Override
    public boolean transform(JsonNode root, CacheSnapshot snap) {
        if (!(root instanceof ObjectNode obj)) {
            return false;
        }
        if (obj.get("rule") instanceof ObjectNode ruleObj) {
            return translateRule(ruleObj, snap);
        }
        if (obj.get("rules") instanceof ArrayNode rules) {
            boolean changed = false;
            for (JsonNode n : rules) {
                if (n instanceof ObjectNode ruleObj && translateRule(ruleObj, snap)) {
                    changed = true;
                }
            }
            return changed;
        }
        return false;
    }

    private boolean translateRule(ObjectNode rule, CacheSnapshot snap) {
        String rk = rule.path("key").asString(null);
        if (rk == null) {
            return false;
        }
        boolean changed = RuleNodeSupport.translateRuleName(rule, snap);
        if (rule.has("htmlDesc")) {
            String koDesc = snap.ruleSections().get(new SectionKey(rk, "default", ""));
            if (koDesc != null) {
                rule.put("htmlDesc", koDesc);
                changed = true;
            }
        }
        if (rule.get("descriptionSections") instanceof ArrayNode sections) {
            for (JsonNode secNode : sections) {
                if (secNode instanceof ObjectNode secObj) {
                    String skey = secObj.path("key").asString("");
                    String ctx = secObj.path("context").path("key").asString("");
                    String ko = snap.ruleSections().get(new SectionKey(rk, skey, ctx));
                    if (ko == null && !ctx.isEmpty()) {
                        ko = snap.ruleSections().get(new SectionKey(rk, skey, ""));
                    }
                    if (ko != null) {
                        secObj.put("content", ko);
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }
}
