package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jaeseongs95.sonarkotranslator.service.JsMessagesParserService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UiSyncTaskTest {

    @Test
    void mergesSplitMessagesBundlesInSortedOrderWithDeterministicOverride(@TempDir Path tempDir) throws Exception {
        Path jsA = tempDir.resolve("messages-administration-abc.js");
        Files.writeString(jsA, "var e={\"core.ok\":`OK`,\"admin.title\":`Admin`,\"dup.key\":`From A`};export{e as t};");
        Path jsM = tempDir.resolve("messages-middle-mno.js");
        Files.writeString(jsM, "var e={\"dup.key\":`From M`,\"mid.only\":`Middle`};export{e as t};");
        Path jsZ = tempDir.resolve("messages-shared-xyz.js");
        Files.writeString(jsZ, "var e={about:`About`,\"shared.hello\":`Hello {name}`,\"dup.key\":`From Z`};export{e as t};");

        Path appJar = buildCoreJar(tempDir);
        List<String> copiedOrder = new ArrayList<>();

        ContainerBridge bridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                if (shellCmd.contains("messages-")) {
                    return "/opt/sonarqube/web/js/messages-shared-xyz.js\n"
                            + "/opt/sonarqube/web/js/messages-administration-abc.js\n"
                            + "/opt/sonarqube/web/js/messages-middle-mno.js\n";
                }
                return "/opt/sonarqube/lib/sonar-application-26.12.0.136340.jar";
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException {
                copiedOrder.add(containerPath);
                Path src = containerPath.contains("messages-administration") ? jsA
                        : containerPath.contains("messages-middle") ? jsM
                        : containerPath.contains("messages-shared") ? jsZ
                        : appJar;
                Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);
            }

            @Override
            public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                return Files.createTempFile(tempDir, prefix, suffix);
            }

            @Override
            public void deleteWorkTempFile(Path tempFile) {
                deleteQuietly(tempFile);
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

        assertThat(copiedOrder).containsExactly(
                "/opt/sonarqube/web/js/messages-administration-abc.js",
                "/opt/sonarqube/web/js/messages-middle-mno.js",
                "/opt/sonarqube/web/js/messages-shared-xyz.js",
                "/opt/sonarqube/lib/sonar-application-26.12.0.136340.jar"
        );
        assertThat(store.callCount).isEqualTo(1);
        assertThat(store.lastScope).isEqualTo("UI");
        assertThat(store.lastVersion).isEqualTo("26.12.0.136340");
        assertThat(store.lastRows).containsExactly(
                new UiSourceRow("about", "UI_FRONTEND", "about", "About"),
                new UiSourceRow("admin.title", "UI_FRONTEND", "admin", "Admin"),
                new UiSourceRow("core.ok", "UI_CORE", "core", "OK"),
                new UiSourceRow("dup.key", "UI_FRONTEND", "dup", "From Z"),
                new UiSourceRow("mid.only", "UI_FRONTEND", "mid", "Middle"),
                new UiSourceRow("shared.hello", "UI_FRONTEND", "shared", "Hello {name}"),
                new UiSourceRow("core.only", "UI_CORE", "core", "Core Only")
        );
    }

    @Test
    void rejectsOversizedSingleMessagesBundleAndCleansUpTempFile(@TempDir Path tempDir) throws Exception {
        Path workDir = Files.createDirectory(tempDir.resolve("work"));
        Path sparse512MiB = tempDir.resolve("oversized-messages.js");
        try (RandomAccessFile raf = new RandomAccessFile(sparse512MiB.toFile(), "rw")) {
            raf.writeBytes("var e={\"a\":\"");
            raf.setLength(512L * 1024 * 1024);
        }

        ContainerBridge bridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                return "/opt/sonarqube/web/js/messages-huge.js\n";
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException {
                Files.copy(sparse512MiB, dest, StandardCopyOption.REPLACE_EXISTING);
            }

            @Override
            public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                return Files.createTempFile(workDir, prefix, suffix);
            }

            @Override
            public void deleteWorkTempFile(Path tempFile) {
                deleteQuietly(tempFile);
            }
        };

        RecordingUiSyncStore store = new RecordingUiSyncStore();
        UiSyncTask task = new UiSyncTask(bridge, new StubSonarApiClient(), new JsMessagesParserService(), store);

        assertThatThrownBy(() -> task.sync(new SyncContext("26.12.0.136340", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(store.callCount).isZero();
        try (var remaining = Files.list(workDir)) {
            assertThat(remaining).isEmpty();
        }
    }

    @Test
    void enforcesMaxBundleCountAndCumulativeSplitBundleByteCeiling(@TempDir Path tempDir) throws Exception {
        Path workDir = Files.createDirectory(tempDir.resolve("work"));
        assertThatThrownBy(() -> new UiSyncTask.BundleLimits(0, 1024, 1024))
                .isInstanceOf(IllegalArgumentException.class);

        // 1) Bundle count ceiling (default 256 -> 257 must fail before any copy)
        String tooManyPaths = IntStream.range(0, UiSyncTask.DEFAULT_MAX_MESSAGES_BUNDLE_COUNT + 1)
                .mapToObj(i -> "/opt/sonarqube/web/js/messages-" + i + ".js")
                .collect(Collectors.joining("\n"));
        ContainerBridge countOverflowBridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                return tooManyPaths;
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest, long maxBytes) {
                throw new AssertionError("Should reject excessive bundle count before copying");
            }

            @Override
            public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                return Files.createTempFile(workDir, prefix, suffix);
            }

            @Override
            public void deleteWorkTempFile(Path tempFile) {
                deleteQuietly(tempFile);
            }
        };
        RecordingUiSyncStore countStore = new RecordingUiSyncStore();
        UiSyncTask countTask = new UiSyncTask(
                countOverflowBridge,
                new StubSonarApiClient(),
                new JsMessagesParserService(),
                countStore
        );
        assertThatThrownBy(() -> countTask.sync(new SyncContext("26.12.0.136340", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed count");
        assertThat(countStore.callCount).isZero();

        // 2) Cumulative byte ceiling across multiple individually legal (<16 MiB) split bundles (>64 MiB total)
        Path chunk15MiB = tempDir.resolve("chunk-15m.js");
        byte[] prefix = ("/*" + "x".repeat(15 * 1024 * 1024 - 64) + "*/var e={\"k\":\"v\"};export{e as t};")
                .getBytes(StandardCharsets.UTF_8);
        Files.write(chunk15MiB, prefix);
        assertThat(Files.size(chunk15MiB)).isLessThan(UiSyncTask.DEFAULT_MAX_SINGLE_BUNDLE_BYTES);

        ContainerBridge cumulativeBridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                return IntStream.range(1, 6)
                        .mapToObj(i -> "/opt/sonarqube/web/js/messages-part" + i + ".js")
                        .collect(Collectors.joining("\n"));
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException {
                if (Files.size(chunk15MiB) > maxBytes) {
                    throw new IOException("Container file exceeds maximum allowed bytes: " + maxBytes);
                }
                Files.copy(chunk15MiB, dest, StandardCopyOption.REPLACE_EXISTING);
            }

            @Override
            public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                return Files.createTempFile(workDir, prefix, suffix);
            }

            @Override
            public void deleteWorkTempFile(Path tempFile) {
                deleteQuietly(tempFile);
            }
        };
        RecordingUiSyncStore cumStore = new RecordingUiSyncStore();
        UiSyncTask cumTask = new UiSyncTask(
                cumulativeBridge,
                new StubSonarApiClient(),
                new JsMessagesParserService(),
                cumStore
        );
        assertThatThrownBy(() -> cumTask.sync(new SyncContext("26.12.0.136340", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes")
                .hasMessageContaining(String.valueOf(UiSyncTask.DEFAULT_MAX_TOTAL_BUNDLE_BYTES));
        assertThat(cumStore.callCount).isZero();
        try (var remaining = Files.list(workDir)) {
            assertThat(remaining).isEmpty();
        }
    }

    @Test
    void rejectsDecompressionBombInCorePropertiesJarWithoutOom(@TempDir Path tempDir) throws Exception {
        Path workDir = Files.createDirectory(tempDir.resolve("work"));
        Path validJs = tempDir.resolve("messages-ok.js");
        Files.writeString(validJs, "var e={\"core.ok\":\"OK\"};export{e as t};");
        Path bombAppJar = tempDir.resolve("bomb-app.jar");
        writeCompressibleJarEntry(bombAppJar, "org/sonar/l10n/core.properties", 256 * 1024 * 1024);
        assertThat(Files.size(bombAppJar)).isLessThan(1024 * 1024L);

        ContainerBridge bridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                return shellCmd.contains("messages-")
                        ? "/opt/sonarqube/web/js/messages-ok.js"
                        : "/opt/sonarqube/lib/sonar-application-26.12.jar";
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException {
                Files.copy(containerPath.contains("messages-") ? validJs : bombAppJar,
                        dest, StandardCopyOption.REPLACE_EXISTING);
            }

            @Override
            public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                return Files.createTempFile(workDir, prefix, suffix);
            }

            @Override
            public void deleteWorkTempFile(Path tempFile) {
                deleteQuietly(tempFile);
            }
        };

        RecordingUiSyncStore store = new RecordingUiSyncStore();
        UiSyncTask task = new UiSyncTask(bridge, new StubSonarApiClient(), new JsMessagesParserService(), store);

        assertThatThrownBy(() -> task.sync(new SyncContext("26.12.0.136340", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(store.callCount).isZero();
        try (var remaining = Files.list(workDir)) {
            assertThat(remaining).isEmpty();
        }
    }

    @Test
    void throwsWhenNoMessagesBundlesFound(@TempDir Path tempDir) {
        ContainerBridge emptyBridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                return "   \n";
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest, long maxBytes) {
                throw new AssertionError("Should not copy when no bundles are listed");
            }

            @Override
            public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                return Files.createTempFile(tempDir, prefix, suffix);
            }

            @Override
            public void deleteWorkTempFile(Path tempFile) {
                deleteQuietly(tempFile);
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

    private static void deleteQuietly(Path tempFile) {
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException ignored) {
            // Test stub cleanup
        }
    }

    static void writeCompressibleJarEntry(Path jarPath, String entryName, int uncompressedBytes) throws IOException {
        byte[] zeros = new byte[64 * 1024];
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath))) {
            jos.putNextEntry(new JarEntry(entryName));
            int remaining = uncompressedBytes;
            while (remaining > 0) {
                int chunk = Math.min(zeros.length, remaining);
                jos.write(zeros, 0, chunk);
                remaining -= chunk;
            }
            jos.closeEntry();
        }
    }

    private static Path buildCoreJar(Path tempDir) throws IOException {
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
        return appJar;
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
        int callCount;

        RecordingUiSyncStore() {
            super(null, null);
        }

        @Override
        public void upsertRows(List<UiSourceRow> rows, String scope, String version, Map<String, String> seedKo) {
            this.lastRows = List.copyOf(rows);
            this.lastScope = scope;
            this.lastVersion = version;
            this.callCount++;
        }
    }
}
