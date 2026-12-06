package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.sync.IssueTemplateTableCallbacks.JarTemplateScanner;
import java.util.Map;

abstract class AbstractTemplateSyncTask implements SyncTask {

    private final String scope;
    private final int order;
    protected final ContainerBridge containerBridge;
    protected final IncrementalDiffExecutor diffExecutor;

    protected AbstractTemplateSyncTask(
            String scope,
            int order,
            ContainerBridge containerBridge,
            IncrementalDiffExecutor diffExecutor
    ) {
        this.scope = scope;
        this.order = order;
        this.containerBridge = containerBridge;
        this.diffExecutor = diffExecutor;
    }

    @Override
    public String scope() {
        return scope;
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public boolean includedInAll() {
        return false;
    }

    protected void syncTemplateJars(
            String scopeLabel,
            String sonarVersion,
            String jarListCommand,
            String existingQuery,
            String existingParam,
            Map<String, IssueTemplateSpec> sourceMap,
            JarTemplateScanner scanner
    ) throws Exception {
        IssueTemplateTableCallbacks.syncFromContainerJars(
                containerBridge,
                diffExecutor,
                new IssueTemplateTableCallbacks.TemplateJarSyncSpec(
                        scopeLabel,
                        sonarVersion,
                        jarListCommand,
                        existingQuery,
                        existingParam
                ),
                sourceMap,
                scanner
        );
    }
}
