package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class RulesSyncTask implements SyncTask {

    private final SonarRuleSourceReader ruleSourceReader;
    private final JdbcClient jdbc;

    public RulesSyncTask(SonarRuleSourceReader ruleSourceReader, JdbcClient jdbc) {
        this.ruleSourceReader = ruleSourceReader;
        this.jdbc = jdbc;
    }

    @Override
    public String scope() {
        return "rules";
    }

    @Override
    public int order() {
        return 40;
    }

    @Override
    public void sync(SyncContext ctx) throws Exception {
        Map<String, RuleSourceRow> sourceMap = ruleSourceReader.readActiveRulesAndSections();

        Map<String, String[]> existing = new HashMap<>();
        jdbc.sql("SELECT rule_key, section_key, context_key, src_sha256, status FROM rule_l10n_ko")
                .query((rs, _i) -> {
                    String pk = rs.getString("rule_key") + "\0" + rs.getString("section_key") + "\0" + rs.getString("context_key");
                    existing.put(pk, new String[]{rs.getString("src_sha256"), rs.getString("status")});
                    return null;
                })
                .list();

        int inserted = 0;
        int updated = 0;
        int unchanged = 0;
        int deprecated = 0;
        for (Map.Entry<String, RuleSourceRow> e : sourceMap.entrySet()) {
            RuleSourceRow src = e.getValue();
            String h = HashUtils.sha256(src.srcText());
            String[] cur = existing.get(e.getKey());
            if (cur == null) {
                jdbc.sql("""
                        INSERT INTO rule_l10n_ko (rule_key, section_key, context_key, language, src_sha256, src_text, status, sonar_version)
                        VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)
                        """)
                        .params(src.ruleKey(), src.sectionKey(), src.contextKey(), src.language(), h, src.srcText(), ctx.sonarVersion())
                        .update();
                inserted++;
            } else if (!cur[0].equals(h)) {
                jdbc.sql("""
                        UPDATE rule_l10n_ko
                           SET language = ?, src_sha256 = ?, src_text = ?, status = 'NEEDS_UPDATE',
                               sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND section_key = ? AND context_key = ?
                        """)
                        .params(src.language(), h, src.srcText(), ctx.sonarVersion(), src.ruleKey(), src.sectionKey(), src.contextKey())
                        .update();
                updated++;
            } else if ("DEPRECATED".equals(cur[1])) {
                jdbc.sql("""
                        UPDATE rule_l10n_ko
                           SET status = CASE WHEN ko_text IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                               modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND section_key = ? AND context_key = ?
                        """)
                        .params(src.ruleKey(), src.sectionKey(), src.contextKey())
                        .update();
                unchanged++;
            } else {
                unchanged++;
            }
        }

        for (Map.Entry<String, String[]> e : existing.entrySet()) {
            if (!sourceMap.containsKey(e.getKey()) && !"DEPRECATED".equals(e.getValue()[1])) {
                String[] parts = e.getKey().split("\0", -1);
                jdbc.sql("UPDATE rule_l10n_ko SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP WHERE rule_key = ? AND section_key = ? AND context_key = ?")
                        .params(parts[0], parts[1], parts[2])
                        .update();
                deprecated++;
            }
        }

        jdbc.sql("""
                INSERT INTO l10n_sync_log (sonar_version, target_scope, inserted_cnt, updated_cnt, unchanged_cnt, deprecated_cnt)
                VALUES (?, 'RULES', ?, ?, ?, ?)
                """)
                .params(ctx.sonarVersion(), inserted, updated, unchanged, deprecated)
                .update();
        System.out.printf("[SYNC RULES] inserted=%d updated=%d unchanged=%d deprecated=%d%n", inserted, updated, unchanged, deprecated);
    }
}
