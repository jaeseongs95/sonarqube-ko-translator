package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jaeseongs95.sonarkotranslator.service.JsMessagesParserService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UiSyncTaskTest {

    @Test
    void mergesSplitMessagesBundlesWithTemplateLiteralsAndCoreProperties(@TempDir Path tempDir) throws Exception {
        Path jsAdmin = tempDir.resolve("messages-administration-abc.js");
        Files.writeString(jsAdmin, "var e={\"core.ok\":`OK`,\"admin.title\":`Admin`};export{e as t};");
        Path jsShared = tempDir.resolve("messages-shared-def.js");
        Files.writeString(jsShared, "var e={about:`About`,\"shared.hello\":`Hello {name}`};export{e as t};");

        Path appJar = tempDir.resolve("sonar-application-26.12.0.136340.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(appJar))) {
            Properties cp = new Properties();
            cp.setProperty("core.ok", "OK");
            cp.setProperty("core.only", "Core Only");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            cp.store(baos, "core");
            jos.putNextEntry(new JarEntry("org/sonar/l10n/core.properties"));
            jos.write(baos.toByteArray());
            jos.closeEntry();
        }

        ContainerBridge bridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                if (shellCmd.contains("messages-")) {
                    return "/opt/sonarqube/web/js/messages-shared-def.js\n/opt/sonarqube/web/js/messages-administration-abc.js\n";
                }
                return "/opt/sonarqube/lib/sonar-application-26.12.0.136340.jar";
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest) throws IOException {
                Path src = containerPath.contains("messages-administration") ? jsAdmin
                        : containerPath.contains("messages-shared") ? jsShared
                        : appJar;
                Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);
            }

            @Override
            public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                return Files.createTempFile(tempDir, prefix, suffix);
            }
        };

        RecordingUiSyncStore store = new RecordingUiSyncStore();
        UiSyncTask task = new UiSyncTask(
                bridge,
                new StubSonarApiClient(),
                new JsMessagesParserService(),
                store
        );

        task.sync(new SyncContext("26.12.0.136340", null));

        assertThat(store.lastScope).isEqualTo("UI");
        assertThat(store.lastVersion).isEqualTo("26.12.0.136340");
        assertThat(store.lastRows).containsExactlyInAnyOrder(
                new UiSourceRow("about", "UI_FRONTEND", "about", "About"),
                new UiSourceRow("admin.title", "UI_FRONTEND", "admin", "Admin"),
                new UiSourceRow("core.ok", "UI_CORE", "core", "OK"),
                new UiSourceRow("core.only", "UI_CORE", "core", "Core Only"),
                new UiSourceRow("shared.hello", "UI_FRONTEND", "shared", "Hello {name}")
        );
    }

    @Test
    void throwsWhenNoMessagesBundlesFound(@TempDir Path tempDir) {
        ContainerBridge emptyBridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                return "   \n";
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest) {
                throw new AssertionError("Should not copy when no bundles are listed");
            }

            @Override
            public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                return Files.createTempFile(tempDir, prefix, suffix);
            }
        };

        UiSyncTask task = new UiSyncTask(
                emptyBridge,
                new StubSonarApiClient(),
                new JsMessagesParserService(),
                new RecordingUiSyncStore()
        );

        assertThatThrownBy(() -> task.sync(new SyncContext("26.12.0.136340", null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("messages-*.js");
    }

    private static final class StubSonarApiClient implements SonarApiClient {
        @Override
        public String fetchVersion() {
            return "26.12.0.136340";
        }

        @Override
        public Map<String, String> fetchKoMessages() {
            return Map.of();
        }
    }

    private static final class RecordingUiSyncStore extends UiSyncStore {
        List<UiSourceRow> lastRows = List.of();
        String lastScope;
        String lastVersion;

        RecordingUiSyncStore() {
            super(null, null);
        }

        @Override
        public void upsertRows(List<UiSourceRow> rows, String scope, String version, Map<String, String> seedKo) {
            this.lastRows = List.copyOf(rows);
            this.lastScope = scope;
            this.lastVersion = version;
        }
    }
}
