package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.sync.BoundedJarReader.DecompressionBudget;
import io.github.jaeseongs95.sonarkotranslator.sync.BoundedJarReader.JarSession;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class DashboardsSyncTask implements SyncTask {

    private final ContainerBridge containerBridge;
    private final ObjectMapper objectMapper;
    private final UiSyncStore syncStore;
    private final Supplier<DecompressionBudget> budgetSupplier;

    @Autowired
    public DashboardsSyncTask(ContainerBridge containerBridge, ObjectMapper objectMapper, UiSyncStore syncStore) {
        this(containerBridge, objectMapper, syncStore, BoundedJarReader::appJarBudget);
    }

    DashboardsSyncTask(
            ContainerBridge containerBridge,
            ObjectMapper objectMapper,
            UiSyncStore syncStore,
            Supplier<DecompressionBudget> budgetSupplier
    ) {
        this.containerBridge = containerBridge;
        this.objectMapper = objectMapper;
        this.syncStore = syncStore;
        this.budgetSupplier = budgetSupplier;
    }

    @Override
    public String scope() {
        return "dashboards";
    }

    @Override
    public int order() {
        return 30;
    }

    @Override
    public void sync(SyncContext ctx) throws Exception {
        String appJar = containerBridge.exec("ls /opt/sonarqube/lib/sonar-application-*.jar | head -n 1").trim();
        Path tmpJar = containerBridge.createWorkTempFile("sq-dash-", ".jar");
        DecompressionBudget budget = budgetSupplier.get();
        List<UiSourceRow> rows = new ArrayList<>();
        try {
            containerBridge.copyFromContainer(appJar, tmpJar, budget.maxJarFileBytes());
            try (JarSession session = budget.openVerifiedJar(tmpJar)) {
                var entries = session.jarFile().entries();
                while (entries.hasMoreElements()) {
                    JarEntry je = entries.nextElement();
                    String name = je.getName();
                    if (!name.startsWith("dashboards/builtins/") || !name.endsWith(".json") || name.endsWith("manifest.json")) {
                        continue;
                    }
                    byte[] entryBytes = session.readEntryBytes(je);
                    collectDashboardRows(objectMapper.readTree(entryBytes), rows);
                }
            }
        } finally {
            Files.deleteIfExists(tmpJar);
        }
        syncStore.upsertRows(rows, "DASHBOARD", ctx.sonarVersion(), Map.of());
    }

    private void collectDashboardRows(JsonNode d, List<UiSourceRow> rows) {
        String dkey = d.path("key").asString("");
        if (dkey.isEmpty()) {
            return;
        }
        addIfNonEmpty(rows, "dashboard." + dkey + ".name", dkey, d.path("name").asString(""));
        addIfNonEmpty(rows, "dashboard." + dkey + ".description", dkey, d.path("description").asString(""));
        if (d.path("layout").isString()) {
            JsonNode layout = objectMapper.readTree(d.get("layout").asString());
            for (JsonNode ch : layout.path("children")) {
                String ck = ch.path("key").asString("");
                if (!ck.isEmpty()) {
                    addIfNonEmpty(rows, "dashboard." + dkey + ".section." + ck + ".name", dkey, ch.path("name").asString(""));
                    addIfNonEmpty(rows, "dashboard." + dkey + ".section." + ck + ".description", dkey, ch.path("description").asString(""));
                }
            }
        }
    }

    private static void addIfNonEmpty(List<UiSourceRow> rows, String msgKey, String category, String value) {
        if (!value.isEmpty()) {
            rows.add(new UiSourceRow(msgKey, "DASHBOARD", category, value));
        }
    }
}
