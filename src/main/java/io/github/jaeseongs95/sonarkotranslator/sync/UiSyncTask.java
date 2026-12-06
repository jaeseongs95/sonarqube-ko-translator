package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.BoundedByteStreams;
import io.github.jaeseongs95.sonarkotranslator.service.JsMessagesParserService;
import io.github.jaeseongs95.sonarkotranslator.sync.BoundedJarReader.DecompressionBudget;
import io.github.jaeseongs95.sonarkotranslator.sync.BoundedJarReader.JarSession;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class UiSyncTask implements SyncTask {

    static final int DEFAULT_MAX_MESSAGES_BUNDLE_COUNT = 256;
    static final long DEFAULT_MAX_SINGLE_BUNDLE_BYTES = 16L * 1024 * 1024;
    static final long DEFAULT_MAX_TOTAL_BUNDLE_BYTES = 64L * 1024 * 1024;

    record BundleLimits(int maxBundleCount, long maxSingleBundleBytes, long maxTotalBundleBytes) {
        BundleLimits {
            if (maxBundleCount <= 0 || maxSingleBundleBytes <= 0 || maxTotalBundleBytes <= 0) {
                throw new IllegalArgumentException("Bundle count and byte ceilings must be positive");
            }
        }
    }

    static final BundleLimits DEFAULT_BUNDLE_LIMITS = new BundleLimits(
            DEFAULT_MAX_MESSAGES_BUNDLE_COUNT,
            DEFAULT_MAX_SINGLE_BUNDLE_BYTES,
            DEFAULT_MAX_TOTAL_BUNDLE_BYTES
    );

    private static final List<String> CORE_BUNDLE_ENTRIES = List.of(
            "org/sonar/l10n/core.properties",
            "org/sonar/l10n/authbitbucket.properties"
    );

    private final ContainerBridge containerBridge;
    private final SonarApiClient sonarApiClient;
    private final JsMessagesParserService jsMessagesParser;
    private final UiSyncStore syncStore;
    private final int maxBundleCount;
    private final long maxSingleBundleBytes;
    private final long maxTotalBundleBytes;
    private final Supplier<DecompressionBudget> appJarBudgetSupplier;

    @Autowired
    public UiSyncTask(
            ContainerBridge containerBridge,
            SonarApiClient sonarApiClient,
            JsMessagesParserService jsMessagesParser,
            UiSyncStore syncStore
    ) {
        this(
                containerBridge,
                sonarApiClient,
                jsMessagesParser,
                syncStore,
                DEFAULT_BUNDLE_LIMITS,
                BoundedJarReader::appJarBudget
        );
    }

    UiSyncTask(
            ContainerBridge containerBridge,
            SonarApiClient sonarApiClient,
            JsMessagesParserService jsMessagesParser,
            UiSyncStore syncStore,
            BundleLimits limits,
            Supplier<DecompressionBudget> appJarBudgetSupplier
    ) {
        this.containerBridge = containerBridge;
        this.sonarApiClient = sonarApiClient;
        this.jsMessagesParser = jsMessagesParser;
        this.syncStore = syncStore;
        this.maxBundleCount = limits.maxBundleCount();
        this.maxSingleBundleBytes = limits.maxSingleBundleBytes();
        this.maxTotalBundleBytes = limits.maxTotalBundleBytes();
        this.appJarBudgetSupplier = appJarBudgetSupplier;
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
        if (jsPaths.size() > maxBundleCount) {
            throw new IOException("SonarQube messages-*.js bundle count (" + jsPaths.size()
                    + ") exceeds maximum allowed count: " + maxBundleCount);
        }

        Map<String, String> jsMsgs = new LinkedHashMap<>();
        long remainingBundleBytes = maxTotalBundleBytes;
        for (String jsPath : jsPaths) {
            byte[] rawBytes = copyAndReadBundle(jsPath, remainingBundleBytes);
            remainingBundleBytes -= rawBytes.length;
            jsMsgs.putAll(jsMessagesParser.parseMessagesBundle(new String(rawBytes, StandardCharsets.UTF_8)));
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

    private byte[] copyAndReadBundle(String jsPath, long remainingBundleBytes) throws Exception {
        long allowedBytes = Math.min(maxSingleBundleBytes, remainingBundleBytes);
        boolean constrainedByTotal = allowedBytes < maxSingleBundleBytes;
        String limitLabel = constrainedByTotal ? "Total messages-*.js bundle content" : "Frontend messages-*.js bundle";
        long reportedCeiling = constrainedByTotal ? maxTotalBundleBytes : maxSingleBundleBytes;
        Path tmpJs = containerBridge.createWorkTempFile("sq-messages-", ".js");
        try {
            containerBridge.copyFromContainer(jsPath, tmpJs, allowedBytes);
            return BoundedByteStreams.readRegularFileBytesNoFollow(tmpJs, allowedBytes, limitLabel);
        } catch (IOException ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("exceeds maximum allowed bytes")) {
                throw new IOException(limitLabel + " exceeds maximum allowed bytes: " + reportedCeiling, ex);
            }
            throw ex;
        } finally {
            Files.deleteIfExists(tmpJs);
        }
    }

    private Map<String, String> readCorePropertiesFromContainer() throws Exception {
        String appJar = containerBridge.exec("ls /opt/sonarqube/lib/sonar-application-*.jar | head -n 1").trim();
        Path tmpJar = containerBridge.createWorkTempFile("sq-app-", ".jar");
        DecompressionBudget budget = appJarBudgetSupplier.get();
        try {
            containerBridge.copyFromContainer(appJar, tmpJar, budget.maxJarFileBytes());
            Properties p = new Properties();
            try (JarSession session = budget.openVerifiedJar(tmpJar)) {
                for (String bundleEntry : CORE_BUNDLE_ENTRIES) {
                    JarEntry entry = session.jarFile().getJarEntry(bundleEntry);
                    if (entry != null) {
                        byte[] entryBytes = session.readEntryBytes(entry);
                        p.load(new ByteArrayInputStream(entryBytes));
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
