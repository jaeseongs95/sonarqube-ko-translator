package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.DiffCallbacks;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.ExistingState;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class RulesSyncTask implements SyncTask {

    private final SonarRuleSourceReader ruleSourceReader;
    private final JdbcClient jdbc;
    private final IncrementalDiffExecutor diffExecutor;

    public RulesSyncTask(SonarRuleSourceReader ruleSourceReader, JdbcClient jdbc, IncrementalDiffExecutor diffExecutor) {
        this.ruleSourceReader = ruleSourceReader;
        this.jdbc = jdbc;
        this.diffExecutor = diffExecutor;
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
        Map<String, ExistingState> existing = new HashMap<>();
        jdbc.sql("SELECT rule_key, section_key, context_key, src_sha256, status FROM rule_l10n_ko")
                .query((rs, _i) -> {
                    String pk = rs.getString("rule_key") + "\0" + rs.getString("section_key") + "\0" + rs.getString("context_key");
                    existing.put(pk, new ExistingState(rs.getString("src_sha256"), rs.getString("status")));
                    return null;
                })
                .list();

        diffExecutor.reconcile("RULES", ctx.sonarVersion(), sourceMap, RuleSourceRow::srcText, existing, new DiffCallbacks<>() {
            @Override
            public void insertNew(RuleSourceRow src, String hash) {
                jdbc.sql("""
                        INSERT INTO rule_l10n_ko (rule_key, section_key, context_key, language, src_sha256, src_text, status, sonar_version)
                        VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)
                        """)
                        .params(src.ruleKey(), src.sectionKey(), src.contextKey(), src.language(), hash, src.srcText(), ctx.sonarVersion())
                        .update();
            }

            @Override
            public void markNeedsUpdate(RuleSourceRow src, String hash) {
                jdbc.sql("""
                        UPDATE rule_l10n_ko
                           SET language = ?, src_sha256 = ?, src_text = ?, status = 'NEEDS_UPDATE',
                               sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND section_key = ? AND context_key = ?
                        """)
                        .params(src.language(), hash, src.srcText(), ctx.sonarVersion(), src.ruleKey(), src.sectionKey(), src.contextKey())
                        .update();
            }

            @Override
            public void reactivate(RuleSourceRow src) {
                jdbc.sql("""
                        UPDATE rule_l10n_ko
                           SET status = CASE WHEN ko_text IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                               modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND section_key = ? AND context_key = ?
                        """)
                        .params(src.ruleKey(), src.sectionKey(), src.contextKey())
                        .update();
            }

            @Override
            public void deprecate(String pk) {
                String[] parts = pk.split("\0", -1);
                jdbc.sql("UPDATE rule_l10n_ko SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP WHERE rule_key = ? AND section_key = ? AND context_key = ?")
                        .params(parts[0], parts[1], parts[2])
                        .update();
            }
        });
    }
}
