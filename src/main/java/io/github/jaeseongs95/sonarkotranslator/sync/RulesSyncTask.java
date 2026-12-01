package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.ExistingState;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class RulesSyncTask implements SyncTask {

    private final SonarRuleSourceReader ruleSourceReader;
    private final IncrementalDiffExecutor diffExecutor;

    public RulesSyncTask(SonarRuleSourceReader ruleSourceReader, IncrementalDiffExecutor diffExecutor) {
        this.ruleSourceReader = ruleSourceReader;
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
        Map<String, ExistingState> existing = diffExecutor.loadExisting(
                "SELECT rule_key, section_key, context_key, src_sha256, status FROM rule_l10n_ko",
                "src_sha256",
                List.of("rule_key", "section_key", "context_key")
        );

        String ver = ctx.sonarVersion();
        diffExecutor.reconcile("RULES", ver, sourceMap, RuleSourceRow::srcText, existing, diffExecutor.jdbcCallbacks(
                """
                INSERT INTO rule_l10n_ko (rule_key, section_key, context_key, language, src_sha256, src_text, status, sonar_version)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)
                """,
                (src, hash) -> new Object[]{
                        src.ruleKey(), src.sectionKey(), src.contextKey(), src.language(), hash, src.srcText(), ver
                },
                """
                UPDATE rule_l10n_ko
                   SET language = ?, src_sha256 = ?, src_text = ?, status = 'NEEDS_UPDATE',
                       sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND section_key = ? AND context_key = ?
                """,
                (src, hash) -> new Object[]{
                        src.language(), hash, src.srcText(), ver, src.ruleKey(), src.sectionKey(), src.contextKey()
                },
                """
                UPDATE rule_l10n_ko
                   SET status = CASE WHEN ko_text IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                       modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND section_key = ? AND context_key = ?
                """,
                src -> new Object[]{src.ruleKey(), src.sectionKey(), src.contextKey()},
                "UPDATE rule_l10n_ko SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP WHERE rule_key = ? AND section_key = ? AND context_key = ?",
                pk -> pk.split("\0", -1)
        ));
    }
}
