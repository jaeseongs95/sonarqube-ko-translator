package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.transform.AnalysisWarningsPayloadTransformer;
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
        Map<String, IssueTemplateSpec> sourceMap = new LinkedHashMap<>();
        IssueTemplateTableCallbacks.syncFromContainerJars(
                containerBridge,
                jdbc,
                diffExecutor,
                "ISSUE_TEMPLATES",
                ctx.sonarVersion(),
                "ls -1 /opt/sonarqube/lib/extensions/sonar-*-plugin-*.jar",
                "SELECT rule_key, template_sha256, status FROM issue_msg_template_ko WHERE rule_key <> ?",
                AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY,
                sourceMap,
                (localJar, fileName, out) -> {
                    String repoKey = extractor.inferRepositoryFromJarName(fileName);
                    if (repoKey == null) {
                        return;
                    }
                    for (IssueTemplateSpec spec : extractor.extractFromJar(localJar, repoKey)) {
                        IssueTemplateTableCallbacks.putSpec(out, spec);
                    }
                }
        );
    }
}
