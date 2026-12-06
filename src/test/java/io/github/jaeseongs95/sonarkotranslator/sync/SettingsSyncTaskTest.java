package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

class SettingsSyncTaskTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final class RecordingUiSyncStore extends UiSyncStore {

        private final List<List<UiSourceRow>> calls = new ArrayList<>();
        private String lastScope;
        private String lastVersion;

        RecordingUiSyncStore() {
            super(null, null);
        }

        @Override
        public void upsertRows(List<UiSourceRow> rows, String scope, String version, Map<String, String> seedKo) {
            calls.add(List.copyOf(rows));
            lastScope = scope;
            lastVersion = version;
        }
    }

    private static final SonarApiClient STUB_API = new SonarApiClient() {
        @Override
        public String fetchVersion() {
            return "26.11.0.1";
        }

        @Override
        public Map<String, String> fetchKoMessages() {
            return Map.of("property.category.Known", "알려진 범주");
        }
    };

    @Test
    void skipsNullAndMissingSettingsPath(@TempDir Path tempDir) throws Exception {
        RecordingUiSyncStore store = new RecordingUiSyncStore();
        SettingsSyncTask task = new SettingsSyncTask(STUB_API, MAPPER, store);

        task.sync(new SyncContext("26.11", null));
        task.sync(new SyncContext("26.11", tempDir.resolve("missing.json").toString()));

        assertThat(store.calls).isEmpty();
    }

    @Test
    void readsPlainJsonAndGzipJsonInputsConsistently(@TempDir Path tempDir) throws Exception {
        String payload = """
                [
                  {"key":"s1","category":"General","name":"Setting Name","description":"Setting Desc"},
                  {"key":"s2","category":"Known","name":"","description":""}
                ]
                """;
        Path plainJson = tempDir.resolve("settings.json");
        Files.writeString(plainJson, payload, StandardCharsets.UTF_8);

        Path gzJson = tempDir.resolve("settings.json.gz");
        try (GZIPOutputStream gos = new GZIPOutputStream(Files.newOutputStream(gzJson))) {
            gos.write(payload.getBytes(StandardCharsets.UTF_8));
        }

        RecordingUiSyncStore plainStore = new RecordingUiSyncStore();
        new SettingsSyncTask(STUB_API, MAPPER, plainStore)
                .sync(new SyncContext("26.11", plainJson.toString()));

        RecordingUiSyncStore gzStore = new RecordingUiSyncStore();
        new SettingsSyncTask(STUB_API, MAPPER, gzStore)
                .sync(new SyncContext("26.11", gzJson.toString()));

        assertThat(plainStore.calls).hasSize(1);
        assertThat(plainStore.lastScope).isEqualTo("SETTING");
        assertThat(plainStore.lastVersion).isEqualTo("26.11");
        assertThat(gzStore.calls).containsExactlyElementsOf(plainStore.calls);
        assertThat(gzStore.calls.getFirst()).extracting(UiSourceRow::msgKey).containsExactly(
                "property.s1.name",
                "property.s1.description",
                "property.category.General"
        );
    }

    @Test
    void rejectsOversizedGzipSettingsJsonOver64MiB(@TempDir Path tempDir) throws Exception {
        Path oversizedGz = tempDir.resolve("oversized-settings.json.gz");
        byte[] kbChunk = " ".repeat(1024).getBytes(StandardCharsets.UTF_8);
        try (GZIPOutputStream gos = new GZIPOutputStream(Files.newOutputStream(oversizedGz))) {
            gos.write("[".getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < 64 * 1024 + 1; i++) {
                gos.write(kbChunk);
            }
            gos.write("]".getBytes(StandardCharsets.UTF_8));
        }

        RecordingUiSyncStore store = new RecordingUiSyncStore();
        SettingsSyncTask task = new SettingsSyncTask(STUB_API, MAPPER, store);

        assertThatThrownBy(() -> task.sync(new SyncContext("26.11", oversizedGz.toString())))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(store.calls).isEmpty();
    }

    @Test
    void rejectsOversizedPlainSettingsJsonOver64MiB(@TempDir Path tempDir) throws Exception {
        Path oversizedPlain = tempDir.resolve("oversized-settings.json");
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(oversizedPlain.toFile(), "rw")) {
            raf.writeBytes("[");
            raf.setLength(io.github.jaeseongs95.sonarkotranslator.seed.JsonFileSupport.DEFAULT_MAX_JSON_BYTES + 1L);
        }

        RecordingUiSyncStore store = new RecordingUiSyncStore();
        SettingsSyncTask task = new SettingsSyncTask(STUB_API, MAPPER, store);

        assertThatThrownBy(() -> task.sync(new SyncContext("26.12", oversizedPlain.toString())))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(store.calls).isEmpty();
    }
}
