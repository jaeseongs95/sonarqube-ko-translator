package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.DiffCallbacks;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.ExistingState;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class UiSyncStore {

    private static final Pattern HANGUL = Pattern.compile("[가-힣]");

    private final JdbcClient jdbc;
    private final IncrementalDiffExecutor diffExecutor;

    public UiSyncStore(JdbcClient jdbc, IncrementalDiffExecutor diffExecutor) {
        this.jdbc = jdbc;
        this.diffExecutor = diffExecutor;
    }

    public void upsertRows(List<UiSourceRow> rows, String scope, String version, Map<String, String> seedKo) {
        if (rows.isEmpty()) {
            return;
        }
        Set<String> types = new HashSet<>();
        for (UiSourceRow r : rows) {
            types.add(r.sourceType());
        }
        Set<String> ownedByOtherType = new HashSet<>(
                jdbc.sql("SELECT msg_key FROM ui_l10n_ko WHERE source_type NOT IN (:types)")
                        .param("types", types)
                        .query(String.class)
                        .list()
        );
        Map<String, UiSourceRow> sources = new LinkedHashMap<>();
        for (UiSourceRow r : rows) {
            if (!ownedByOtherType.contains(r.msgKey())) {
                sources.put(r.msgKey(), r);
            }
        }
        Map<String, ExistingState> existing = new HashMap<>();
        jdbc.sql("SELECT msg_key, src_sha256, status FROM ui_l10n_ko WHERE source_type IN (:types)")
                .param("types", types)
                .query((rs, _i) -> {
                    existing.put(rs.getString("msg_key"), new ExistingState(rs.getString("src_sha256"), rs.getString("status")));
                    return null;
                })
                .list();

        diffExecutor.reconcile(scope, version, sources, UiSourceRow::srcText, existing, new DiffCallbacks<>() {
            @Override
            public void insertNew(UiSourceRow r, String hash) {
                String ko = seedKo.get(r.msgKey());
                boolean translated = ko != null && HANGUL.matcher(ko).find();
                jdbc.sql("""
                        INSERT INTO ui_l10n_ko (msg_key, source_type, category, src_sha256, src_text, ko_text, status, sonar_version)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                        .params(r.msgKey(), r.sourceType(), r.category(), hash, r.srcText(),
                                translated ? ko : null, translated ? "TRANSLATED" : "PENDING", version)
                        .update();
            }

            @Override
            public void markNeedsUpdate(UiSourceRow r, String hash) {
                jdbc.sql("""
                        UPDATE ui_l10n_ko
                           SET source_type = ?, category = ?, src_sha256 = ?, src_text = ?,
                               status = 'NEEDS_UPDATE', sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                         WHERE msg_key = ?
                        """)
                        .params(r.sourceType(), r.category(), hash, r.srcText(), version, r.msgKey())
                        .update();
            }

            @Override
            public void reactivate(UiSourceRow r) {
                jdbc.sql("""
                        UPDATE ui_l10n_ko
                           SET status = CASE WHEN ko_text IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                               modi_dttm = CURRENT_TIMESTAMP
                         WHERE msg_key = ?
                        """)
                        .param(r.msgKey())
                        .update();
            }

            @Override
            public void deprecate(String msgKey) {
                jdbc.sql("UPDATE ui_l10n_ko SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP WHERE msg_key = ?")
                        .param(msgKey)
                        .update();
            }
        });
    }
}
