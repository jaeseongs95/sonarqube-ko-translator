package io.github.jaeseongs95.sonarkotranslator.cache;

import java.time.OffsetDateTime;
import java.util.Map;

public record CacheSnapshot(
        Map<String, String> ruleNames,
        Map<SectionKey, String> ruleSections,
        Map<String, String> dashboards,
        OffsetDateTime lastModi
) {
    public static final CacheSnapshot EMPTY = new CacheSnapshot(Map.of(), Map.of(), Map.of(), null);

    public boolean isEmpty() {
        return ruleNames.isEmpty() && ruleSections.isEmpty() && dashboards.isEmpty();
    }
}
