package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.transform.IssueMessageTranslator.TranslatedMessage;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Translates SonarQube Compute Engine and scanner analysis warning payloads across all CE status endpoints.
 */
@Component
public class AnalysisWarningsPayloadTransformer implements ApiPayloadTransformer {

    public static final String WARNING_RULE_KEY = "__analysis_warning__";

    private static final List<String> PATHS = List.of(
            "/api/ce/analysis_status",
            "/api/ce/task",
            "/api/ce/component",
            "/api/ce/activity"
    );

    private final IssueMessageTranslator issueTranslator;

    public AnalysisWarningsPayloadTransformer(IssueMessageTranslator issueTranslator) {
        this.issueTranslator = issueTranslator;
    }

    @Override
    public List<String> routePaths() {
        return PATHS;
    }

    @Override
    public boolean supports(String path) {
        return path != null && PATHS.contains(path);
    }

    @Override
    public boolean transform(JsonNode root, CacheSnapshot snap) {
        if (!(root instanceof ObjectNode obj)) {
            return false;
        }
        boolean changed = false;

        if (obj.get("component") instanceof ObjectNode comp
                && comp.get("warnings") instanceof ArrayNode compWarnings) {
            for (JsonNode w : compWarnings) {
                if (w instanceof ObjectNode warnObj) {
                    changed |= issueTranslator.applyMessageField(
                            warnObj, "message", "messageFormattings", WARNING_RULE_KEY, snap);
                }
            }
        }

        changed |= translateTaskObject(obj.get("task"), snap);
        changed |= translateTaskObject(obj.get("current"), snap);
        changed |= translateTaskArray(obj.get("tasks"), snap);
        changed |= translateTaskArray(obj.get("queue"), snap);
        return changed;
    }

    private boolean translateTaskArray(JsonNode node, CacheSnapshot snap) {
        if (!(node instanceof ArrayNode tasks)) {
            return false;
        }
        boolean changed = false;
        for (JsonNode t : tasks) {
            changed |= translateTaskObject(t, snap);
        }
        return changed;
    }

    private boolean translateTaskObject(JsonNode node, CacheSnapshot snap) {
        if (!(node instanceof ObjectNode taskObj)) {
            return false;
        }
        boolean changed = false;
        changed |= translateStringArray(taskObj.get("warnings"), snap);
        changed |= translateStringArray(taskObj.get("infoMessages"), snap);
        return changed;
    }

    private boolean translateStringArray(JsonNode node, CacheSnapshot snap) {
        if (!(node instanceof ArrayNode arr)) {
            return false;
        }
        boolean changed = false;
        for (int i = 0; i < arr.size(); i++) {
            String src = arr.get(i).asString(null);
            if (src == null || src.isBlank()) {
                continue;
            }
            TranslatedMessage translated = issueTranslator.translate(WARNING_RULE_KEY, src, null, snap);
            if (translated != null && !translated.text().equals(src)) {
                arr.set(i, translated.text());
                changed = true;
            }
        }
        return changed;
    }
}
