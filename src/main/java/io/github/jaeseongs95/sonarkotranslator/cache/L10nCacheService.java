package io.github.jaeseongs95.sonarkotranslator.cache;

import io.github.jaeseongs95.sonarkotranslator.sync.IssueTemplateCompiler;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * In-memory localization cache backed by ANSI SQL queries against {@code sonar_l10n_ko}.
 */
@Service
public class L10nCacheService implements L10nCacheReader, L10nCacheReloader {

    private static final Logger log = LoggerFactory.getLogger(L10nCacheService.class);

    private final JdbcClient jdbc;
    private final AtomicReference<CacheSnapshot> snapshotRef = new AtomicReference<>(CacheSnapshot.EMPTY);

    public L10nCacheService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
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

    @Override
    public synchronized boolean reload(boolean force) {
        OffsetDateTime latest = jdbc.sql("""
                SELECT MAX(modi_dttm)
                  FROM (
                      SELECT MAX(modi_dttm) AS modi_dttm FROM rule_l10n_ko WHERE status = 'TRANSLATED'
                      UNION ALL
                      SELECT MAX(modi_dttm) AS modi_dttm FROM ui_l10n_ko WHERE status = 'TRANSLATED'
                      UNION ALL
                      SELECT MAX(modi_dttm) AS modi_dttm FROM issue_msg_ko WHERE status = 'TRANSLATED'
                      UNION ALL
                      SELECT MAX(modi_dttm) AS modi_dttm FROM issue_msg_template_ko WHERE status = 'TRANSLATED'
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
        Map<String, String> uiMessages = new HashMap<>();
        jdbc.sql("""
                SELECT msg_key, source_type, ko_text
                  FROM ui_l10n_ko
                 WHERE status = 'TRANSLATED'
                   AND ko_text IS NOT NULL
                   AND source_type IN ('DASHBOARD', 'UI_CORE', 'UI_FRONTEND', 'SETTING')
                """)
                .query((rs, _rowNum) -> {
                    String msgKey = rs.getString("msg_key");
                    String sourceType = rs.getString("source_type");
                    String koText = rs.getString("ko_text");
                    if ("DASHBOARD".equals(sourceType)) {
                        dashboards.put(msgKey, koText);
                    } else {
                        uiMessages.put(msgKey, koText);
                    }
                    return null;
                })
                .list();

        Map<IssueMsgKey, String> issueMessages = new HashMap<>();
        jdbc.sql("""
                SELECT rule_key, src_text, ko_text
                  FROM issue_msg_ko
                 WHERE status = 'TRANSLATED' AND ko_text IS NOT NULL
                """)
                .query((rs, _rowNum) -> {
                    issueMessages.put(new IssueMsgKey(rs.getString("rule_key"), rs.getString("src_text")),
                            rs.getString("ko_text"));
                    return null;
                })
                .list();

        Map<String, List<CompiledIssueTemplate>> rawTemplates = new HashMap<>();
        jdbc.sql("""
                SELECT rule_key, match_regex, ko_template, priority
                  FROM issue_msg_template_ko
                 WHERE status = 'TRANSLATED' AND ko_template IS NOT NULL
                 ORDER BY priority ASC, CHAR_LENGTH(src_template) DESC
                """)
                .query((rs, _rowNum) -> {
                    String rk = rs.getString("rule_key");
                    String regex = rs.getString("match_regex");
                    String koTpl = rs.getString("ko_template");
                    int prio = rs.getInt("priority");
                    if (!IssueTemplateCompiler.isLinearSafeRegex(regex)) {
                        log.warn("Skipping unsafe non-linear issue template regex for {}", rk);
                        return null;
                    }
                    try {
                        Pattern compiled = Pattern.compile(regex);
                        rawTemplates.computeIfAbsent(rk, _k -> new ArrayList<>())
                                .add(new CompiledIssueTemplate(rk, compiled, koTpl, prio));
                    } catch (PatternSyntaxException e) {
                        log.warn("Skipping invalid issue template regex for {}: {}", rk, e.getMessage());
                    }
                    return null;
                })
                .list();

        Map<String, List<CompiledIssueTemplate>> immutableTemplates = new HashMap<>();
        for (Map.Entry<String, List<CompiledIssueTemplate>> e : rawTemplates.entrySet()) {
            immutableTemplates.put(e.getKey(), List.copyOf(e.getValue()));
        }

        snapshotRef.set(new CacheSnapshot(
                Map.copyOf(names),
                Map.copyOf(sections),
                Map.copyOf(dashboards),
                Map.copyOf(uiMessages),
                Map.copyOf(issueMessages),
                Map.copyOf(immutableTemplates),
                latest
        ));
        log.info("Loaded l10n cache: ruleNames={}, ruleSections={}, dashboards={}, uiMessages={}, issueMessages={}, issueTemplateRules={}",
                names.size(), sections.size(), dashboards.size(), uiMessages.size(), issueMessages.size(), immutableTemplates.size());
        return true;
    }
}
