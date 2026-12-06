package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import io.github.jaeseongs95.sonarkotranslator.sync.BoundedJarReader.DecompressionBudget;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.DiffCallbacks;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.ExistingState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Shared container-JAR scanning and ANSI SQL persistence helpers for {@code issue_msg_template_ko}.
 */
final class IssueTemplateTableCallbacks {

    @FunctionalInterface
    interface JarTemplateScanner {
        void scan(
                Path localJar,
                String remoteFileName,
                DecompressionBudget budget,
                Map<String, IssueTemplateSpec> out
        ) throws Exception;
    }

    private IssueTemplateTableCallbacks() {
    }

    static void putSpec(Map<String, IssueTemplateSpec> sourceMap, IssueTemplateSpec spec) {
        String pk = spec.ruleKey() + "\0" + HashUtils.sha256(spec.srcTemplate());
        sourceMap.putIfAbsent(pk, spec);
    }

    record TemplateJarSyncSpec(
            String scopeLabel,
            String sonarVersion,
            String jarListCommand,
            String existingQuery,
            String existingParam
    ) {
    }

    static void syncFromContainerJars(
            ContainerBridge containerBridge,
            IncrementalDiffExecutor diffExecutor,
            TemplateJarSyncSpec syncSpec,
            Map<String, IssueTemplateSpec> sourceMap,
            JarTemplateScanner scanner
    ) throws Exception {
        syncFromContainerJars(
                containerBridge,
                diffExecutor,
                syncSpec,
                sourceMap,
                BoundedJarReader.pluginScanBudget(),
                scanner
        );
    }

    static void syncFromContainerJars(
            ContainerBridge containerBridge,
            IncrementalDiffExecutor diffExecutor,
            TemplateJarSyncSpec syncSpec,
            Map<String, IssueTemplateSpec> sourceMap,
            DecompressionBudget budget,
            JarTemplateScanner scanner
    ) throws Exception {
        String jarListing = containerBridge.exec(syncSpec.jarListCommand()).trim();
        for (String line : jarListing.split("\\R")) {
            String remoteJar = line.trim();
            if (remoteJar.isEmpty()) {
                continue;
            }
            String fileName = Path.of(remoteJar).getFileName().toString();
            Path tmpJar = containerBridge.createWorkTempFile("sq-tpl-", ".jar");
            try {
                containerBridge.copyFromContainer(remoteJar, tmpJar, budget.maxJarFileBytes());
                scanner.scan(tmpJar, fileName, budget, sourceMap);
            } finally {
                Files.deleteIfExists(tmpJar);
            }
        }

        Map<String, ExistingState> existing = diffExecutor.loadExisting(
                syncSpec.existingQuery(),
                "template_sha256",
                List.of("rule_key", "template_sha256"),
                syncSpec.existingParam()
        );

        diffExecutor.reconcile(
                syncSpec.scopeLabel(),
                syncSpec.sonarVersion(),
                sourceMap,
                IssueTemplateSpec::srcTemplate,
                existing,
                forScope(diffExecutor, syncSpec.sonarVersion())
        );
    }

    static DiffCallbacks<String, IssueTemplateSpec> forScope(IncrementalDiffExecutor diffExecutor, String sonarVersion) {
        return diffExecutor.jdbcCallbacks(
                """
                INSERT INTO issue_msg_template_ko (rule_key, template_sha256, src_template, match_regex, priority, status, sonar_version)
                VALUES (?, ?, ?, ?, ?, 'PENDING', ?)
                """,
                (spec, hash) -> new Object[]{
                        spec.ruleKey(), hash, spec.srcTemplate(), spec.matchRegex(), spec.priority(), sonarVersion
                },
                """
                UPDATE issue_msg_template_ko
                   SET src_template = ?, match_regex = ?, priority = ?, status = 'NEEDS_UPDATE',
                       sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND template_sha256 = ?
                """,
                (spec, hash) -> new Object[]{
                        spec.srcTemplate(), spec.matchRegex(), spec.priority(), sonarVersion, spec.ruleKey(), hash
                },
                """
                UPDATE issue_msg_template_ko
                   SET match_regex = ?, priority = ?,
                       status = CASE WHEN ko_template IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                       modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND template_sha256 = ?
                """,
                spec -> new Object[]{
                        spec.matchRegex(), spec.priority(), spec.ruleKey(), HashUtils.sha256(spec.srcTemplate())
                },
                """
                UPDATE issue_msg_template_ko
                   SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND template_sha256 = ?
                """,
                pk -> pk.split("\0", 2)
        );
    }
}
