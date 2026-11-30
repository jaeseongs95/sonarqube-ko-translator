package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class IssuesPayloadTransformer implements ApiPayloadTransformer {

    private final IssueMessageTranslator issueTranslator;

    public IssuesPayloadTransformer(IssueMessageTranslator issueTranslator) {
        this.issueTranslator = issueTranslator;
    }

    @Override
    public List<String> routePaths() {
        return List.of("/api/issues/search", "/api/issues/list");
    }

    @Override
    public boolean supports(String path) {
        return "/api/issues/search".equals(path) || "/api/issues/list".equals(path);
    }

    @Override
    public boolean transform(JsonNode root, CacheSnapshot snap) {
        if (!(root instanceof ObjectNode obj)) {
            return false;
        }
        boolean changed = false;
        if (obj.get("rules") instanceof ArrayNode rules) {
            for (JsonNode n : rules) {
                if (n instanceof ObjectNode ruleObj && RuleNodeSupport.translateRuleName(ruleObj, snap)) {
                    changed = true;
                }
            }
        }
        if (obj.get("issues") instanceof ArrayNode issues) {
            for (JsonNode n : issues) {
                if (n instanceof ObjectNode issueObj) {
                    String rk = issueObj.path("rule").asString(null);
                    changed |= issueTranslator.applyMessageField(issueObj, "message", "messageFormattings", rk, snap);
                    changed |= issueTranslator.translateFlows(issueObj, rk, snap);
                }
            }
        }
        return changed;
    }
}
