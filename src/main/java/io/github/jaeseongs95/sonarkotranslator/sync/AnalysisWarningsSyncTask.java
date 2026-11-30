package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.transform.AnalysisWarningsPayloadTransformer;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Synchronizes CE and scanner analysis warning message templates into {@code issue_msg_template_ko}.
 */
@Component
public class AnalysisWarningsSyncTask implements SyncTask {

    private static final String WARNING_RULE_KEY = AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY;

    private final ContainerBridge containerBridge;
    private final WarningTemplateExtractor extractor;
    private final JdbcClient jdbc;
    private final IncrementalDiffExecutor diffExecutor;

    public AnalysisWarningsSyncTask(
            ContainerBridge containerBridge,
            WarningTemplateExtractor extractor,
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
        return "warnings";
    }

    @Override
    public int order() {
        return 70;
    }

    @Override
    public boolean includedInAll() {
        return false;
    }

    @Override
    public void sync(SyncContext ctx) throws Exception {
        Map<String, IssueTemplateSpec> sourceMap = new LinkedHashMap<>();
        for (IssueTemplateSpec spec : extractor.curatedCompositeTemplates()) {
            IssueTemplateTableCallbacks.putSpec(sourceMap, spec);
        }
        IssueTemplateTableCallbacks.syncFromContainerJars(
                containerBridge,
                jdbc,
                diffExecutor,
                "ANALYSIS_WARNINGS",
                ctx.sonarVersion(),
                "sh -c 'ls -1 /opt/sonarqube/lib/sonar-application-*.jar /opt/sonarqube/lib/scanner/sonar-scanner-engine-*.jar /opt/sonarqube/lib/extensions/sonar-*-plugin-*.jar 2>/dev/null || true'",
                "SELECT rule_key, template_sha256, status FROM issue_msg_template_ko WHERE rule_key = ?",
                WARNING_RULE_KEY,
                sourceMap,
                (localJar, _fileName, out) -> {
                    for (IssueTemplateSpec spec : extractor.extractFromJar(localJar)) {
                        IssueTemplateTableCallbacks.putSpec(out, spec);
                    }
                }
        );
    }
}
