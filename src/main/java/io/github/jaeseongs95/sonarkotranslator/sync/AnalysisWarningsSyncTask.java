package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.transform.AnalysisWarningsPayloadTransformer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * Synchronizes CE and scanner analysis warning message templates into {@code issue_msg_template_ko}.
 */
@Component
public class AnalysisWarningsSyncTask extends AbstractTemplateSyncTask {

    private static final String WARNING_RULE_KEY = AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY;

    private final WarningTemplateExtractor extractor;

    public AnalysisWarningsSyncTask(
            ContainerBridge containerBridge,
            WarningTemplateExtractor extractor,
            IncrementalDiffExecutor diffExecutor
    ) {
        super("warnings", 70, containerBridge, diffExecutor);
        this.extractor = extractor;
    }

    @Override
    public void sync(SyncContext ctx) throws Exception {
        Map<String, IssueTemplateSpec> sourceMap = new LinkedHashMap<>();
        for (IssueTemplateSpec spec : extractor.curatedCompositeTemplates()) {
            IssueTemplateTableCallbacks.putSpec(sourceMap, spec);
        }
        syncTemplateJars(
                "ANALYSIS_WARNINGS",
                ctx.sonarVersion(),
                "ls -1 /opt/sonarqube/lib/sonar-application-*.jar /opt/sonarqube/lib/scanner/sonar-scanner-engine-*.jar /opt/sonarqube/lib/extensions/sonar-*-plugin-*.jar 2>/dev/null || true",
                "SELECT rule_key, template_sha256, status FROM issue_msg_template_ko WHERE rule_key = ?",
                WARNING_RULE_KEY,
                sourceMap,
                (localJar, _fileName, budget, out) -> {
                    for (IssueTemplateSpec spec : extractor.extractFromJar(localJar, budget)) {
                        IssueTemplateTableCallbacks.putSpec(out, spec);
                    }
                }
        );
    }
}
