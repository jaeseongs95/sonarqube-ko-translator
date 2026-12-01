package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class IncrementalDiffExecutor {

    public record ExistingState(String srcSha256, String status) {
    }

    public interface DiffCallbacks<K, S> {
        void insertNew(S source, String sha256);

        void markNeedsUpdate(S source, String sha256);

        void reactivate(S source);

        void deprecate(K key);
    }

    private final JdbcClient jdbc;

    public IncrementalDiffExecutor(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Map<String, ExistingState> loadExisting(
            String sql,
            String shaColumn,
            List<String> pkColumns,
            Object... queryParams
    ) {
        Map<String, ExistingState> existing = new HashMap<>();
        var spec = jdbc.sql(sql);
        if (queryParams.length > 0) {
            spec = spec.params(queryParams);
        }
        spec.query((rs, _i) -> {
            StringBuilder pk = new StringBuilder();
            for (int i = 0; i < pkColumns.size(); i++) {
                if (i > 0) {
                    pk.append('\0');
                }
                pk.append(rs.getString(pkColumns.get(i)));
            }
            existing.put(pk.toString(), new ExistingState(rs.getString(shaColumn), rs.getString("status")));
            return null;
        }).list();
        return existing;
    }

    public <S> DiffCallbacks<String, S> jdbcCallbacks(
            String insertSql,
            BiFunction<S, String, Object[]> insertParams,
            String updateSql,
            BiFunction<S, String, Object[]> updateParams,
            String reactivateSql,
            Function<S, Object[]> reactivateParams,
            String deprecateSql,
            Function<String, Object[]> deprecateParams
    ) {
        return new DiffCallbacks<>() {
            @Override
            public void insertNew(S src, String hash) {
                jdbc.sql(insertSql).params(insertParams.apply(src, hash)).update();
            }

            @Override
            public void markNeedsUpdate(S src, String hash) {
                jdbc.sql(updateSql).params(updateParams.apply(src, hash)).update();
            }

            @Override
            public void reactivate(S src) {
                jdbc.sql(reactivateSql).params(reactivateParams.apply(src)).update();
            }

            @Override
            public void deprecate(String pk) {
                jdbc.sql(deprecateSql).params(deprecateParams.apply(pk)).update();
            }
        };
    }

    public <K, S> void reconcile(
            String scope,
            String sonarVersion,
            Map<K, S> sources,
            Function<S, String> textExtractor,
            Map<K, ExistingState> existing,
            DiffCallbacks<K, S> callbacks
    ) {
        int inserted = 0;
        int updated = 0;
        int unchanged = 0;
        int deprecated = 0;

        for (Map.Entry<K, S> entry : sources.entrySet()) {
            S src = entry.getValue();
            String hash = HashUtils.sha256(textExtractor.apply(src));
            ExistingState cur = existing.get(entry.getKey());
            if (cur == null) {
                callbacks.insertNew(src, hash);
                inserted++;
            } else if (!cur.srcSha256().equals(hash)) {
                callbacks.markNeedsUpdate(src, hash);
                updated++;
            } else if ("DEPRECATED".equals(cur.status())) {
                callbacks.reactivate(src);
                unchanged++;
            } else {
                unchanged++;
            }
        }

        for (Map.Entry<K, ExistingState> entry : existing.entrySet()) {
            if (!sources.containsKey(entry.getKey()) && !"DEPRECATED".equals(entry.getValue().status())) {
                callbacks.deprecate(entry.getKey());
                deprecated++;
            }
        }

        jdbc.sql("""
                INSERT INTO l10n_sync_log (sonar_version, target_scope, inserted_cnt, updated_cnt, unchanged_cnt, deprecated_cnt)
                VALUES (?, ?, ?, ?, ?, ?)
                """)
                .params(sonarVersion, scope, inserted, updated, unchanged, deprecated)
                .update();
        System.out.printf("[SYNC %s] inserted=%d updated=%d unchanged=%d deprecated=%d%n",
                scope, inserted, updated, unchanged, deprecated);
    }
}
