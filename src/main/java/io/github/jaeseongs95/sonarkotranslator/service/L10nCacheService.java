package io.github.jaeseongs95.sonarkotranslator.service;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class L10nCacheService {

    private static final Logger log = LoggerFactory.getLogger(L10nCacheService.class);

    public record SectionKey(String ruleKey, String sectionKey, String contextKey) {
    }

    public record CacheSnapshot(
            Map<String, String> ruleNames,
            Map<SectionKey, String> ruleSections,
            Map<String, String> dashboards,
            OffsetDateTime lastModi
    ) {
        public static final CacheSnapshot EMPTY = new CacheSnapshot(Map.of(), Map.of(), Map.of(), null);
    }

    private final JdbcClient jdbc;
    private final AtomicReference<CacheSnapshot> snapshotRef = new AtomicReference<>(CacheSnapshot.EMPTY);

    public L10nCacheService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public CacheSnapshot snapshot() {
        return snapshotRef.get();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        try {
            reload(true);
        } catch (Exception e) {
            log.warn("Initial l10n cache load failed (will retry on schedule): {}", e.getMessage());
        }
    }

    @Scheduled(fixedDelayString = "${sonar.l10n.reload-interval-ms:60000}")
    public void scheduledReload() {
        try {
            reload(false);
        } catch (Exception e) {
            log.warn("Scheduled l10n cache reload failed: {}", e.getMessage());
        }
    }

    public synchronized boolean reload(boolean force) {
        OffsetDateTime latest = jdbc.sql("""
                SELECT MAX(modi_dttm)
                  FROM (
                      SELECT MAX(modi_dttm) AS modi_dttm FROM rule_l10n_ko WHERE status = 'TRANSLATED'
                      UNION ALL
                      SELECT MAX(modi_dttm) AS modi_dttm FROM ui_l10n_ko WHERE source_type = 'DASHBOARD' AND status = 'TRANSLATED'
                  ) combined
                """)
                .query(OffsetDateTime.class)
                .optional()
                .orElse(null);

        CacheSnapshot current = snapshotRef.get();
        if (!force && current.lastModi() != null && current.lastModi().equals(latest)) {
            return false;
        }

        Map<String, String> names = new HashMap<>();
        Map<SectionKey, String> sections = new HashMap<>();

        jdbc.sql("""
                SELECT rule_key, section_key, COALESCE(context_key, '') AS context_key, ko_text
                  FROM rule_l10n_ko
                 WHERE status = 'TRANSLATED' AND ko_text IS NOT NULL
                """)
                .query((rs, _rowNum) -> {
                    String rk = rs.getString("rule_key");
                    String sk = rs.getString("section_key");
                    String ck = rs.getString("context_key");
                    String ko = rs.getString("ko_text");
                    if ("__name__".equals(sk)) {
                        names.put(rk, ko);
                    } else {
                        sections.put(new SectionKey(rk, sk, ck), ko);
                    }
                    return null;
                })
                .list();

        Map<String, String> dashboards = new HashMap<>();
        jdbc.sql("""
                SELECT msg_key, ko_text
                  FROM ui_l10n_ko
                 WHERE source_type = 'DASHBOARD' AND status = 'TRANSLATED' AND ko_text IS NOT NULL
                """)
                .query((rs, _rowNum) -> {
                    dashboards.put(rs.getString("msg_key"), rs.getString("ko_text"));
                    return null;
                })
                .list();

        snapshotRef.set(new CacheSnapshot(
                Map.copyOf(names),
                Map.copyOf(sections),
                Map.copyOf(dashboards),
                latest
        ));
        log.info("Loaded l10n cache: ruleNames={}, ruleSections={}, dashboards={}",
                names.size(), sections.size(), dashboards.size());
        return true;
    }
}
