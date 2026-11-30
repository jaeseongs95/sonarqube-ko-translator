package io.github.jaeseongs95.sonarkotranslator.cache;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

public record CacheSnapshot(
        Map<String, String> ruleNames,
        Map<SectionKey, String> ruleSections,
        Map<String, String> dashboards,
        Map<String, String> uiMessages,
        Map<IssueMsgKey, String> issueMessages,
        Map<String, List<CompiledIssueTemplate>> issueTemplates,
        OffsetDateTime lastModi
) {
    public static final CacheSnapshot EMPTY = new CacheSnapshot(Map.of(), Map.of(), Map.of(), null);

    public CacheSnapshot(
            Map<String, String> ruleNames,
            Map<SectionKey, String> ruleSections,
            Map<String, String> dashboards,
            OffsetDateTime lastModi
    ) {
        this(ruleNames, ruleSections, dashboards, Map.of(), Map.of(), Map.of(), lastModi);
    }

    public boolean isEmpty() {
        return ruleNames.isEmpty()
                && ruleSections.isEmpty()
                && dashboards.isEmpty()
                && uiMessages.isEmpty()
                && issueMessages.isEmpty()
                && issueTemplates.isEmpty();
    }
}
