package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import java.util.HashMap;
import java.util.HashSet;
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

    public UiSyncStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void upsertRows(List<UiSourceRow> rows, String scope, String version, Map<String, String> seedKo) {
        if (rows.isEmpty()) {
            return;
        }
        Set<String> types = new HashSet<>();
        for (UiSourceRow r : rows) {
            types.add(r.sourceType());
        }
        Map<String, String[]> existing = new HashMap<>();
        jdbc.sql("SELECT msg_key, src_sha256, status FROM ui_l10n_ko WHERE source_type IN (:types)")
                .param("types", types)
                .query((rs, _i) -> {
                    existing.put(rs.getString("msg_key"), new String[]{rs.getString("src_sha256"), rs.getString("status")});
                    return null;
                })
                .list();

        int inserted = 0;
        int updated = 0;
        int unchanged = 0;
        int deprecated = 0;
        Set<String> seen = new HashSet<>();

        for (UiSourceRow r : rows) {
            seen.add(r.msgKey());
            String hash = HashUtils.sha256(r.srcText());
            String[] cur = existing.get(r.msgKey());
            if (cur == null) {
                String ko = seedKo.get(r.msgKey());
                boolean translated = ko != null && HANGUL.matcher(ko).find();
                jdbc.sql("""
                        INSERT INTO ui_l10n_ko (msg_key, source_type, category, src_sha256, src_text, ko_text, status, sonar_version)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                        .params(r.msgKey(), r.sourceType(), r.category(), hash, r.srcText(),
                                translated ? ko : null, translated ? "TRANSLATED" : "PENDING", version)
                        .update();
                inserted++;
            } else if (!cur[0].equals(hash)) {
                jdbc.sql("""
                        UPDATE ui_l10n_ko
                           SET source_type = ?, category = ?, src_sha256 = ?, src_text = ?,
                               status = 'NEEDS_UPDATE', sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                         WHERE msg_key = ?
                        """)
                        .params(r.sourceType(), r.category(), hash, r.srcText(), version, r.msgKey())
                        .update();
                updated++;
            } else if ("DEPRECATED".equals(cur[1])) {
                jdbc.sql("""
                        UPDATE ui_l10n_ko
                           SET status = CASE WHEN ko_text IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                               modi_dttm = CURRENT_TIMESTAMP
                         WHERE msg_key = ?
                        """)
                        .param(r.msgKey())
                        .update();
                unchanged++;
            } else {
                unchanged++;
            }
        }

        for (Map.Entry<String, String[]> e : existing.entrySet()) {
            if (!seen.contains(e.getKey()) && !"DEPRECATED".equals(e.getValue()[1])) {
                jdbc.sql("UPDATE ui_l10n_ko SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP WHERE msg_key = ?")
                        .param(e.getKey())
                        .update();
                deprecated++;
            }
        }

        jdbc.sql("""
                INSERT INTO l10n_sync_log (sonar_version, target_scope, inserted_cnt, updated_cnt, unchanged_cnt, deprecated_cnt)
                VALUES (?, ?, ?, ?, ?, ?)
                """)
                .params(version, scope, inserted, updated, unchanged, deprecated)
                .update();
        System.out.printf("[SYNC %s] inserted=%d updated=%d unchanged=%d deprecated=%d%n", scope, inserted, updated, unchanged, deprecated);
    }
}
