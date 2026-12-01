package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.ExistingState;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class IssuesSyncTask implements SyncTask {

    private final SonarIssueSourceReader issueSourceReader;
    private final IncrementalDiffExecutor diffExecutor;

    public IssuesSyncTask(SonarIssueSourceReader issueSourceReader, IncrementalDiffExecutor diffExecutor) {
        this.issueSourceReader = issueSourceReader;
        this.diffExecutor = diffExecutor;
    }

    @Override
    public String scope() {
        return "issues";
    }

    @Override
    public int order() {
        return 50;
    }

    @Override
    public void sync(SyncContext ctx) throws Exception {
        Map<String, IssueSourceRow> sourceMap = issueSourceReader.readDistinctIssueMessages();
        Map<String, ExistingState> existing = diffExecutor.loadExisting(
                "SELECT rule_key, src_sha256, status FROM issue_msg_ko",
                "src_sha256",
                List.of("rule_key", "src_sha256")
        );

        String ver = ctx.sonarVersion();
        diffExecutor.reconcile("ISSUES", ver, sourceMap, IssueSourceRow::message, existing, diffExecutor.jdbcCallbacks(
                """
                INSERT INTO issue_msg_ko (rule_key, src_sha256, src_text, status, sonar_version)
                VALUES (?, ?, ?, 'PENDING', ?)
                """,
                (src, hash) -> new Object[]{src.ruleKey(), hash, src.message(), ver},
                """
                UPDATE issue_msg_ko
                   SET src_text = ?, status = 'NEEDS_UPDATE', sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND src_sha256 = ?
                """,
                (src, hash) -> new Object[]{src.message(), ver, src.ruleKey(), hash},
                """
                UPDATE issue_msg_ko
                   SET status = CASE WHEN ko_text IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                       modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND src_text = ?
                """,
                src -> new Object[]{src.ruleKey(), src.message()},
                """
                UPDATE issue_msg_ko
                   SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND src_sha256 = ?
                """,
                pk -> pk.split("\0", 2)
        ));
    }
}
