package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.DiffCallbacks;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor.ExistingState;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

@Component
public class IssueTemplatesSyncTask implements SyncTask {

    private final ContainerBridge containerBridge;
    private final AnalyzerTemplateExtractor extractor;
    private final JdbcClient jdbc;
    private final IncrementalDiffExecutor diffExecutor;

    public IssueTemplatesSyncTask(
            ContainerBridge containerBridge,
            AnalyzerTemplateExtractor extractor,
            JdbcClient jdbc,
            IncrementalDiffExecutor diffExecutor
    ) {
        this.containerBridge = containerBridge;
        this.extractor = extractor;
        this.jdbc = jdbc;
        this.diffExecutor = diffExecutor;
    }

    @Override
    public String scope() {
        return "issue-templates";
    }

    @Override
    public int order() {
        return 60;
    }

    @Override
    public boolean includedInAll() {
        return false;
    }

    @Override
    public void sync(SyncContext ctx) throws Exception {
        String jarListing = containerBridge.exec("ls -1 /opt/sonarqube/lib/extensions/sonar-*-plugin-*.jar").trim();
        Map<String, IssueTemplateSpec> sourceMap = new LinkedHashMap<>();

        for (String line : jarListing.split("\\R")) {
            String remoteJar = line.trim();
            if (remoteJar.isEmpty()) {
                continue;
            }
            String fileName = Path.of(remoteJar).getFileName().toString();
            String repoKey = extractor.inferRepositoryFromJarName(fileName);
            if (repoKey == null) {
                continue;
            }
            Path tmpJar = containerBridge.createWorkTempFile("sq-plugin-", ".jar");
            try {
                containerBridge.copyFromContainer(remoteJar, tmpJar);
                for (IssueTemplateSpec spec : extractor.extractFromJar(tmpJar, repoKey)) {
                    String pk = spec.ruleKey() + "\0" + HashUtils.sha256(spec.srcTemplate());
                    sourceMap.putIfAbsent(pk, spec);
                }
            } finally {
                Files.deleteIfExists(tmpJar);
            }
        }

        Map<String, ExistingState> existing = new HashMap<>();
        jdbc.sql("SELECT rule_key, template_sha256, status FROM issue_msg_template_ko")
                .query((rs, _i) -> {
                    String pk = rs.getString("rule_key") + "\0" + rs.getString("template_sha256");
                    existing.put(pk, new ExistingState(rs.getString("template_sha256"), rs.getString("status")));
                    return null;
                })
                .list();

        diffExecutor.reconcile("ISSUE_TEMPLATES", ctx.sonarVersion(), sourceMap, IssueTemplateSpec::srcTemplate, existing, new DiffCallbacks<>() {
            @Override
            public void insertNew(IssueTemplateSpec spec, String hash) {
                jdbc.sql("""
                        INSERT INTO issue_msg_template_ko (rule_key, template_sha256, src_template, match_regex, priority, status, sonar_version)
                        VALUES (?, ?, ?, ?, ?, 'PENDING', ?)
                        """)
                        .params(spec.ruleKey(), hash, spec.srcTemplate(), spec.matchRegex(), spec.priority(), ctx.sonarVersion())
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
                        .params(spec.srcTemplate(), spec.matchRegex(), spec.priority(), ctx.sonarVersion(), spec.ruleKey(), hash)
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
        });
    }
}
