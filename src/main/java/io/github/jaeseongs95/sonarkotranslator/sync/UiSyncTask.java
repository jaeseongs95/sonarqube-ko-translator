package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.JsMessagesParserService;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.springframework.stereotype.Component;

@Component
public class UiSyncTask implements SyncTask {

    private static final List<String> CORE_BUNDLE_ENTRIES = List.of(
            "org/sonar/l10n/core.properties",
            "org/sonar/l10n/authbitbucket.properties"
    );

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
        String jsPathsRaw = containerBridge.exec("ls -1 /opt/sonarqube/web/js/messages-*.js");
        List<String> jsPaths = jsPathsRaw.lines()
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .sorted()
                .toList();
        if (jsPaths.isEmpty()) {
            throw new IllegalStateException("No SonarQube messages-*.js files found in container");
        }

        Map<String, String> jsMsgs = new LinkedHashMap<>();
        for (String jsPath : jsPaths) {
            Path tmpJs = containerBridge.createWorkTempFile("sq-messages-", ".js");
            try {
                containerBridge.copyFromContainer(jsPath, tmpJs);
                jsMsgs.putAll(jsMessagesParser.parseMessagesBundle(Files.readString(tmpJs, StandardCharsets.UTF_8)));
            } finally {
                Files.deleteIfExists(tmpJs);
            }
        }

        Map<String, String> koApi = sonarApiClient.fetchKoMessages();
        Map<String, String> coreProps = readCorePropertiesFromContainer();

        List<UiSourceRow> rows = new ArrayList<>();
        jsMsgs.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
            String k = e.getKey();
            String stype = coreProps.containsKey(k) ? "UI_CORE" : "UI_FRONTEND";
            String cat = k.contains(".") ? k.substring(0, k.indexOf('.')) : k;
            rows.add(new UiSourceRow(k, stype, cat, e.getValue()));
        });
        coreProps.entrySet().stream()
                .filter(e -> !jsMsgs.containsKey(e.getKey()))
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> {
                    String k = e.getKey();
                    String cat = k.contains(".") ? k.substring(0, k.indexOf('.')) : k;
                    rows.add(new UiSourceRow(k, "UI_CORE", cat, e.getValue()));
                });
        syncStore.upsertRows(rows, "UI", ctx.sonarVersion(), koApi);
    }

    private Map<String, String> readCorePropertiesFromContainer() throws Exception {
        String appJar = containerBridge.exec("ls /opt/sonarqube/lib/sonar-application-*.jar | head -n 1").trim();
        Path tmpJar = containerBridge.createWorkTempFile("sq-app-", ".jar");
        try {
            containerBridge.copyFromContainer(appJar, tmpJar);
            Properties p = new Properties();
            try (JarFile jf = new JarFile(tmpJar.toFile())) {
                for (String bundleEntry : CORE_BUNDLE_ENTRIES) {
                    JarEntry entry = jf.getJarEntry(bundleEntry);
                    if (entry != null) {
                        try (InputStream is = jf.getInputStream(entry)) {
                            p.load(is);
                        }
                    }
                }
            }
            Map<String, String> coreProps = new LinkedHashMap<>();
            for (String key : p.stringPropertyNames()) {
                coreProps.put(key, p.getProperty(key));
            }
            return coreProps;
        } finally {
            Files.deleteIfExists(tmpJar);
        }
    }
}
