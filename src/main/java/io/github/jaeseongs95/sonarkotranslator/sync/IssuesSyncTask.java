package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.DiffCallbacks;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.ExistingState;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class IssuesSyncTask implements SyncTask {

    private final SonarIssueSourceReader issueSourceReader;
    private final JdbcClient jdbc;
    private final IncrementalDiffExecutor diffExecutor;

    public IssuesSyncTask(
            SonarIssueSourceReader issueSourceReader,
            JdbcClient jdbc,
            IncrementalDiffExecutor diffExecutor
    ) {
        this.issueSourceReader = issueSourceReader;
        this.jdbc = jdbc;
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
        Map<String, ExistingState> existing = new HashMap<>();
        jdbc.sql("SELECT rule_key, src_sha256, status FROM issue_msg_ko")
                .query((rs, _i) -> {
                    String pk = rs.getString("rule_key") + "\0" + rs.getString("src_sha256");
                    existing.put(pk, new ExistingState(rs.getString("src_sha256"), rs.getString("status")));
                    return null;
                })
                .list();

        diffExecutor.reconcile("ISSUES", ctx.sonarVersion(), sourceMap, IssueSourceRow::message, existing, new DiffCallbacks<>() {
            @Override
            public void insertNew(IssueSourceRow src, String hash) {
                jdbc.sql("""
                        INSERT INTO issue_msg_ko (rule_key, src_sha256, src_text, status, sonar_version)
                        VALUES (?, ?, ?, 'PENDING', ?)
                        """)
                        .params(src.ruleKey(), hash, src.message(), ctx.sonarVersion())
                        .update();
            }

            @Override
            public void markNeedsUpdate(IssueSourceRow src, String hash) {
                // Hash is part of the primary key; unchanged content keeps hash identical.
                jdbc.sql("""
                        UPDATE issue_msg_ko
                           SET src_text = ?, status = 'NEEDS_UPDATE', sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND src_sha256 = ?
                        """)
                        .params(src.message(), ctx.sonarVersion(), src.ruleKey(), hash)
                        .update();
            }

            @Override
            public void reactivate(IssueSourceRow src) {
                jdbc.sql("""
                        UPDATE issue_msg_ko
                           SET status = CASE WHEN ko_text IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                               modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND src_text = ?
                        """)
                        .params(src.ruleKey(), src.message())
                        .update();
            }

            @Override
            public void deprecate(String pk) {
                String[] parts = pk.split("\0", 2);
                jdbc.sql("""
                        UPDATE issue_msg_ko
                           SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND src_sha256 = ?
                        """)
                        .params(parts[0], parts[1])
                        .update();
            }
        });
    }
}
