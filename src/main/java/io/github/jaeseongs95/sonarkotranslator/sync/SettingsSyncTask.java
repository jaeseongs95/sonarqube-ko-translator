package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.seed.JsonFileSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class SettingsSyncTask implements SyncTask {

    private final SonarApiClient sonarApiClient;
    private final ObjectMapper objectMapper;
    private final UiSyncStore syncStore;

    public SettingsSyncTask(SonarApiClient sonarApiClient, ObjectMapper objectMapper, UiSyncStore syncStore) {
        this.sonarApiClient = sonarApiClient;
        this.objectMapper = objectMapper;
        this.syncStore = syncStore;
    }

    @Override
    public String scope() {
        return "settings";
    }

    @Override
    public int order() {
        return 20;
    }

    @Override
    public void sync(SyncContext ctx) throws Exception {
        String settingsPathStr = ctx.settingsJsonPath();
        if (settingsPathStr == null) {
            return;
        }
        Path settingsJson = Path.of(settingsPathStr);
        if (!Files.exists(settingsJson)) {
            return;
        }

        JsonNode arr = JsonFileSupport.readJsonAny(objectMapper, settingsJson);
        Map<String, String> koApi = sonarApiClient.fetchKoMessages();
        List<UiSourceRow> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Set<String> categories = new HashSet<>();

        for (JsonNode d : arr) {
            String key = d.path("key").asString("");
            String cat = d.path("category").asString("");
            if (!cat.isBlank()) {
                categories.add(cat);
            }
            String name = d.path("name").asString("").trim();
            if (!name.isEmpty() && seen.add("property." + key + ".name")) {
                rows.add(new UiSourceRow("property." + key + ".name", "SETTING", cat, name));
            }
            String desc = d.path("description").asString("").trim();
            if (!desc.isEmpty() && seen.add("property." + key + ".description")) {
                rows.add(new UiSourceRow("property." + key + ".description", "SETTING", cat, desc));
            }
        }
        for (String cat : categories.stream().sorted().toList()) {
            String mk = "property.category." + cat;
            if (!koApi.containsKey(mk) && seen.add(mk)) {
                rows.add(new UiSourceRow(mk, "SETTING", "category", cat));
            }
        }
        syncStore.upsertRows(rows, "SETTING", ctx.sonarVersion(), koApi);
    }
}
