package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import java.util.Map;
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
