package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.transform.AnalysisWarningsPayloadTransformer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class IssueTemplatesSyncTask extends AbstractTemplateSyncTask {

    private final AnalyzerTemplateExtractor extractor;

    public IssueTemplatesSyncTask(
            ContainerBridge containerBridge,
            AnalyzerTemplateExtractor extractor,
            IncrementalDiffExecutor diffExecutor
    ) {
        super("issue-templates", 60, containerBridge, diffExecutor);
        this.extractor = extractor;
    }

    @Override
    public void sync(SyncContext ctx) throws Exception {
        Map<String, IssueTemplateSpec> sourceMap = new LinkedHashMap<>();
        syncTemplateJars(
                "ISSUE_TEMPLATES",
                ctx.sonarVersion(),
                "ls -1 /opt/sonarqube/lib/extensions/sonar-*-plugin-*.jar",
                "SELECT rule_key, template_sha256, status FROM issue_msg_template_ko WHERE rule_key <> ?",
                AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY,
                sourceMap,
                (localJar, fileName, budget, out) -> {
                    String repoKey = extractor.inferRepositoryFromJarName(fileName);
                    if (repoKey == null) {
                        return;
                    }
                    for (IssueTemplateSpec spec : extractor.extractFromJar(localJar, repoKey, budget)) {
                        IssueTemplateTableCallbacks.putSpec(out, spec);
                    }
                }
        );
    }
}
