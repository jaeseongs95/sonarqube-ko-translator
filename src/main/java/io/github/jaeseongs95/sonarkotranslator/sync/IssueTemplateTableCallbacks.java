package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.DiffCallbacks;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.ExistingState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Shared container-JAR scanning and ANSI SQL persistence helpers for {@code issue_msg_template_ko}.
 */
final class IssueTemplateTableCallbacks {

    @FunctionalInterface
    interface JarTemplateScanner {
        void scan(Path localJar, String remoteFileName, Map<String, IssueTemplateSpec> out) throws Exception;
    }

    private IssueTemplateTableCallbacks() {
    }

    static void putSpec(Map<String, IssueTemplateSpec> sourceMap, IssueTemplateSpec spec) {
        String pk = spec.ruleKey() + "\0" + HashUtils.sha256(spec.srcTemplate());
        sourceMap.putIfAbsent(pk, spec);
    }

    static void syncFromContainerJars(
            ContainerBridge containerBridge,
            JdbcClient jdbc,
            IncrementalDiffExecutor diffExecutor,
            String scopeLabel,
            String sonarVersion,
            String jarListCommand,
            String existingQuery,
            String existingParam,
            Map<String, IssueTemplateSpec> sourceMap,
            JarTemplateScanner scanner
    ) throws Exception {
        String jarListing = containerBridge.exec(jarListCommand).trim();
        for (String line : jarListing.split("\\R")) {
            String remoteJar = line.trim();
            if (remoteJar.isEmpty()) {
                continue;
            }
            String fileName = Path.of(remoteJar).getFileName().toString();
            Path tmpJar = containerBridge.createWorkTempFile("sq-tpl-", ".jar");
            try {
                containerBridge.copyFromContainer(remoteJar, tmpJar);
                scanner.scan(tmpJar, fileName, sourceMap);
            } finally {
                Files.deleteIfExists(tmpJar);
            }
        }

        Map<String, ExistingState> existing = new HashMap<>();
        jdbc.sql(existingQuery)
                .param(existingParam)
                .query((rs, _i) -> {
                    String pk = rs.getString("rule_key") + "\0" + rs.getString("template_sha256");
                    existing.put(pk, new ExistingState(rs.getString("template_sha256"), rs.getString("status")));
                    return null;
                })
                .list();

        diffExecutor.reconcile(
                scopeLabel,
                sonarVersion,
                sourceMap,
                IssueTemplateSpec::srcTemplate,
                existing,
                forScope(jdbc, sonarVersion)
        );
    }

    static DiffCallbacks<String, IssueTemplateSpec> forScope(JdbcClient jdbc, String sonarVersion) {
        return new DiffCallbacks<>() {
            @Override
            public void insertNew(IssueTemplateSpec spec, String hash) {
                jdbc.sql("""
                        INSERT INTO issue_msg_template_ko (rule_key, template_sha256, src_template, match_regex, priority, status, sonar_version)
                        VALUES (?, ?, ?, ?, ?, 'PENDING', ?)
                        """)
                        .params(spec.ruleKey(), hash, spec.srcTemplate(), spec.matchRegex(), spec.priority(), sonarVersion)
                        .update();
            }

            @Override
            public void markNeedsUpdate(IssueTemplateSpec spec, String hash) {
                jdbc.sql("""
                        UPDATE issue_msg_template_ko
                           SET src_template = ?, match_regex = ?, priority = ?, status = 'NEEDS_UPDATE',
                               sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND template_sha256 = ?
                        """)
                        .params(spec.srcTemplate(), spec.matchRegex(), spec.priority(), sonarVersion, spec.ruleKey(), hash)
                        .update();
            }

            @Override
            public void reactivate(IssueTemplateSpec spec) {
                jdbc.sql("""
                        UPDATE issue_msg_template_ko
                           SET match_regex = ?, priority = ?,
                               status = CASE WHEN ko_template IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                               modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND template_sha256 = ?
                        """)
                        .params(spec.matchRegex(), spec.priority(), spec.ruleKey(), HashUtils.sha256(spec.srcTemplate()))
                        .update();
            }

            @Override
            public void deprecate(String pk) {
                String[] parts = pk.split("\0", 2);
                jdbc.sql("""
                        UPDATE issue_msg_template_ko
                           SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND template_sha256 = ?
                        """)
                        .params(parts[0], parts[1])
                        .update();
            }
        };
    }
}
