package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.JsMessagesParserService;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.springframework.stereotype.Component;

@Component
public class UiSyncTask implements SyncTask {

    private final ContainerBridge containerBridge;
    private final SonarApiClient sonarApiClient;
    private final JsMessagesParserService jsMessagesParser;
    private final UiSyncStore syncStore;

    public UiSyncTask(
            ContainerBridge containerBridge,
            SonarApiClient sonarApiClient,
            JsMessagesParserService jsMessagesParser,
            UiSyncStore syncStore
    ) {
        this.containerBridge = containerBridge;
        this.sonarApiClient = sonarApiClient;
        this.jsMessagesParser = jsMessagesParser;
        this.syncStore = syncStore;
    }

    @Override
    public String scope() {
        return "ui";
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public void sync(SyncContext ctx) throws Exception {
        String jsPath = containerBridge.exec("ls /opt/sonarqube/web/js/messages-*.js | head -n 1").trim();
        Path tmpJs = containerBridge.createWorkTempFile("sq-messages-", ".js");
        try {
            containerBridge.copyFromContainer(jsPath, tmpJs);
            Map<String, String> jsMsgs = jsMessagesParser.parseMessagesBundle(Files.readString(tmpJs, StandardCharsets.UTF_8));
            Map<String, String> koApi = sonarApiClient.fetchKoMessages();
            Set<String> coreKeys = readCorePropertyKeysFromContainer();

            List<UiSourceRow> rows = new ArrayList<>();
            jsMsgs.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
                String k = e.getKey();
                String stype = coreKeys.contains(k) ? "UI_CORE" : "UI_FRONTEND";
                String cat = k.contains(".") ? k.substring(0, k.indexOf('.')) : k;
                rows.add(new UiSourceRow(k, stype, cat, e.getValue()));
            });
            syncStore.upsertRows(rows, "UI", ctx.sonarVersion(), koApi);
        } finally {
            Files.deleteIfExists(tmpJs);
        }
    }

    private Set<String> readCorePropertyKeysFromContainer() throws Exception {
        String appJar = containerBridge.exec("ls /opt/sonarqube/lib/sonar-application-*.jar | head -n 1").trim();
        Path tmpJar = containerBridge.createWorkTempFile("sq-app-", ".jar");
        try {
            containerBridge.copyFromContainer(appJar, tmpJar);
            Properties p = new Properties();
            try (JarFile jf = new JarFile(tmpJar.toFile())) {
                JarEntry entry = jf.getJarEntry("org/sonar/l10n/core.properties");
                if (entry != null) {
                    try (InputStream is = jf.getInputStream(entry)) {
                        p.load(is);
                    }
                }
            }
            return p.stringPropertyNames();
        } finally {
            Files.deleteIfExists(tmpJar);
        }
    }
}
