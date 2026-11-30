package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import tools.jackson.databind.node.ObjectNode;

final class RuleNodeSupport {

    private RuleNodeSupport() {
    }

    static boolean translateRuleName(ObjectNode rule, CacheSnapshot snap) {
        String rk = rule.path("key").asString(null);
        if (rk == null) {
            return false;
        }
        String koName = snap.ruleNames().get(rk);
        if (koName != null) {
            rule.put("name", koName);
            return true;
        }
        return false;
    }
}
