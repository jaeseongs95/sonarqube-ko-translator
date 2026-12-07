package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import io.github.jaeseongs95.sonarkotranslator.service.BoundedByteStreams;
import io.github.jaeseongs95.sonarkotranslator.service.JsMessagesParserService;
import io.github.jaeseongs95.sonarkotranslator.sync.BoundedJarReader.DecompressionBudget;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class BoundedJarAndSyncTasksLimitsTest {

    @Test
    void rejectsOversizedClassAndDashboardJarEntriesAndCumulativeZipBombsWithoutOom(@TempDir Path tempDir)
            throws Exception {
        assertThatThrownBy(() -> new DecompressionBudget(0, 1, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DecompressionBudget(1, 0, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DecompressionBudget(1, 1, 0, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DecompressionBudget(1, 1, 1, 0))
                .isInstanceOf(IllegalArgumentException.class);

        Path workDir = Files.createDirectory(tempDir.resolve("work"));
        Path sampleFile = tempDir.resolve("sample.txt");
        Files.writeString(sampleFile, "hello", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> BoundedByteStreams.readRegularFileBytesNoFollow(sampleFile, -1L, "sample"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BoundedByteStreams.verifyRegularFileNoFollow(workDir))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("Non-regular file rejected");
        try (InputStream maxCeilingIn = BoundedByteStreams.limit(
                new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8)), Long.MAX_VALUE, "huge")) {
            byte[] buf = new byte[16];
            int n = maxCeilingIn.read(buf, 0, buf.length);
            assertThat(new String(buf, 0, n, StandardCharsets.UTF_8)).isEqualTo("abc");
        }

        // 1) JarClassScanner & IssueTemplatesSyncTask: ~260 KiB JAR with 256 MiB .class entry
        Path bombClassJar = tempDir.resolve("sonar-java-plugin-bomb.jar");
        UiSyncTaskTest.writeCompressibleJarEntry(bombClassJar, "org/sonar/java/checks/BombCheck.class", 256 * 1024 * 1024);
        assertThat(Files.size(bombClassJar)).isLessThan(1024 * 1024L);

        AtomicInteger classConsumerCalls = new AtomicInteger();
        assertThatThrownBy(() -> JarClassScanner.scanClassEntries(
                bombClassJar,
                name -> name.endsWith(".class"),
                (_n, _b) -> classConsumerCalls.incrementAndGet(),
                BoundedJarReader.pluginScanBudget()))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(classConsumerCalls.get()).isZero();

        // Corrupt deflate payload inside a valid ZIP envelope propagates non-ceiling IOException verbatim
        Path corruptDeflateJar = tempDir.resolve("corrupt-deflate.jar");
        byte[] validEntryJarBytes;
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(corruptDeflateJar))) {
            jos.putNextEntry(new JarEntry("CorruptCheck.class"));
            jos.write("compressible-payload-".repeat(200).getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        validEntryJarBytes = Files.readAllBytes(corruptDeflateJar);
        // Flip compressed data bytes right after the local file header + 18-byte entry name
        int dataOffset = 30 + "CorruptCheck.class".length();
        for (int i = dataOffset; i < Math.min(validEntryJarBytes.length, dataOffset + 12); i++) {
            validEntryJarBytes[i] ^= (byte) 0xFF;
        }
        Files.write(corruptDeflateJar, validEntryJarBytes);
        assertThatThrownBy(() -> JarClassScanner.scanClassEntries(
                corruptDeflateJar,
                name -> name.endsWith(".class"),
                (_n, _b) -> {},
                BoundedJarReader.pluginScanBudget()))
                .isInstanceOf(ZipException.class);

        JdbcTemplate tpl = initTemplateTable("jar_limits_db");
        IncrementalDiffExecutor diffExecutor = new IncrementalDiffExecutor(JdbcClient.create(tpl.getDataSource()));
        IssueTemplatesSyncTask tplTask = new IssueTemplatesSyncTask(
                singleFileCopyBridge(workDir, "/opt/sonarqube/lib/extensions/sonar-java-plugin-bomb.jar", bombClassJar),
                new AnalyzerTemplateExtractor(new IssueTemplateCompiler()),
                diffExecutor
        );
        assertThatThrownBy(() -> tplTask.sync(new SyncContext("26.12.0.136340", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(tpl.queryForObject("SELECT COUNT(*) FROM issue_msg_template_ko", Integer.class)).isZero();
        try (var remaining = Files.list(workDir)) {
            assertThat(remaining).isEmpty();
        }

        // 2) DashboardsSyncTask: ~260 KiB JAR with 256 MiB dashboards/builtins/bomb.json entry
        Path bombDashJar = tempDir.resolve("sonar-application-bomb.jar");
        UiSyncTaskTest.writeCompressibleJarEntry(bombDashJar, "dashboards/builtins/bomb.json", 256 * 1024 * 1024);
        assertThat(Files.size(bombDashJar)).isLessThan(1024 * 1024L);

        AtomicInteger mapperCalls = new AtomicInteger();
        ObjectMapper trackingMapper = new ObjectMapper() {
            @Override
            public JsonNode readTree(byte[] content) throws JacksonException {
                mapperCalls.incrementAndGet();
                return super.readTree(content);
            }
        };
        AtomicInteger dashStoreCalls = new AtomicInteger();
        UiSyncStore trackingStore = new UiSyncStore(null, null) {
            @Override
            public void upsertRows(List<UiSourceRow> rows, String scope, String version, Map<String, String> seedKo) {
                dashStoreCalls.incrementAndGet();
            }
        };
        DashboardsSyncTask dashTask = new DashboardsSyncTask(
                singleFileCopyBridge(workDir, "/opt/sonarqube/lib/sonar-application-bomb.jar", bombDashJar),
                trackingMapper,
                trackingStore
        );
        assertThatThrownBy(() -> dashTask.sync(new SyncContext("26.12.0.136340", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(mapperCalls.get()).isZero();
        assertThat(dashStoreCalls.get()).isZero();
        try (var remaining = Files.list(workDir)) {
            assertThat(remaining).isEmpty();
        }

        // 3) Per-JAR and cross-JAR sync cumulative decompression ceilings (entries individually <= entry ceiling)
        Path multiEntryJar = tempDir.resolve("multi-entry.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(multiEntryJar))) {
            byte[] payload = "a".repeat(2048).getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 4; i++) {
                jos.putNextEntry(new JarEntry("e" + i + ".class"));
                jos.write(payload);
                jos.closeEntry();
            }
        }
        DecompressionBudget tinyJarFileBudget = new DecompressionBudget(16, 4096, 4096, 4096);
        assertThatThrownBy(() -> tinyJarFileBudget.openVerifiedJar(multiEntryJar))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");

        DecompressionBudget perJarBudget = new DecompressionBudget(1024 * 1024, 4096, 5000, 20_000);
        assertThatThrownBy(() -> JarClassScanner.scanClassEntries(multiEntryJar, _n -> true, (_n, _b) -> {}, perJarBudget))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes")
                .hasMessageContaining("5000");

        DecompressionBudget crossJarBudget = new DecompressionBudget(1024 * 1024, 4096, 10_000, 12_000);
        ContainerBridge twoJarsBridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                return "/opt/sq/sonar-java-plugin-1.jar\n/opt/sq/sonar-python-plugin-2.jar\n";
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException {
                Files.copy(multiEntryJar, dest, StandardCopyOption.REPLACE_EXISTING);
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
        assertThatThrownBy(() -> IssueTemplateTableCallbacks.syncFromContainerJars(
                twoJarsBridge,
                diffExecutor,
                new IssueTemplateTableCallbacks.TemplateJarSyncSpec(
                        "ISSUE_TEMPLATES",
                        "26.12",
                        "ls",
                        "SELECT rule_key, template_sha256, status FROM issue_msg_template_ko WHERE rule_key <> ?",
                        "__none__"
                ),
                new LinkedHashMap<>(),
                crossJarBudget,
                (localJar, _fn, budget, _out) ->
                        JarClassScanner.scanClassEntries(localJar, _n -> true, (_n, _b) -> {}, budget)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes")
                .hasMessageContaining("12000");
        assertThat(tpl.queryForObject("SELECT COUNT(*) FROM issue_msg_template_ko", Integer.class)).isZero();
        try (var remaining = Files.list(workDir)) {
            assertThat(remaining).isEmpty();
        }
    }

    @Test
    void rejectsNonRegularLinkDestinationsAtSyncTaskReadBoundariesWithZeroDbWrites(@TempDir Path tempDir)
            throws Exception {
        Path workDir = Files.createDirectory(tempDir.resolve("work"));
        Path outsideDir = Files.createDirectory(tempDir.resolve("outside"));
        Path canary = outsideDir.resolve("canary.txt");
        Files.writeString(canary, "DO-NOT-READ", StandardCharsets.UTF_8);

        ContainerBridge reparseReplacingBridge = new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                if (shellCmd.contains("messages-")) {
                    return "/opt/sonarqube/web/js/messages-1.js";
                }
                return "/opt/sonarqube/lib/extensions/sonar-java-plugin-1.jar";
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException {
                Files.deleteIfExists(dest);
                try {
                    DockerContainerBridgeTest.createDirectoryLinkOrJunction(dest, outsideDir);
                } catch (Exception e) {
                    throw new IOException(e);
                }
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

        List<UiSourceRow> uiWrites = new ArrayList<>();
        UiSyncStore store = new UiSyncStore(null, null) {
            @Override
            public void upsertRows(List<UiSourceRow> rows, String scope, String version, Map<String, String> seedKo) {
                uiWrites.addAll(rows);
            }
        };

        UiSyncTask uiTask = new UiSyncTask(
                reparseReplacingBridge,
                new SonarApiClient() {
                    @Override
                    public String fetchVersion() {
                        return "26.12";
                    }

                    @Override
                    public Map<String, String> fetchKoMessages() {
                        return Map.of();
                    }
                },
                new JsMessagesParserService(),
                store
        );
        assertThatThrownBy(() -> uiTask.sync(new SyncContext("26.12", null)))
                .isInstanceOf(IOException.class);
        assertThat(uiWrites).isEmpty();
        assertThat(Files.readString(canary, StandardCharsets.UTF_8)).isEqualTo("DO-NOT-READ");
        try (var remaining = Files.list(workDir)) {
            assertThat(remaining).isEmpty();
        }

        DashboardsSyncTask dashTask = new DashboardsSyncTask(reparseReplacingBridge, new ObjectMapper(), store);
        assertThatThrownBy(() -> dashTask.sync(new SyncContext("26.12", null)))
                .isInstanceOf(IOException.class);
        assertThat(uiWrites).isEmpty();
        try (var remaining = Files.list(workDir)) {
            assertThat(remaining).isEmpty();
        }

        JdbcTemplate tpl = initTemplateTable("reparse_task_db");
        IssueTemplatesSyncTask tplTask = new IssueTemplatesSyncTask(
                reparseReplacingBridge,
                new AnalyzerTemplateExtractor(new IssueTemplateCompiler()),
                new IncrementalDiffExecutor(JdbcClient.create(tpl.getDataSource()))
        );
        assertThatThrownBy(() -> tplTask.sync(new SyncContext("26.12", null)))
                .isInstanceOf(IOException.class);
        assertThat(tpl.queryForObject("SELECT COUNT(*) FROM issue_msg_template_ko", Integer.class)).isZero();
        assertThat(Files.exists(canary, LinkOption.NOFOLLOW_LINKS)).isTrue();
        try (var remaining = Files.list(workDir)) {
            assertThat(remaining).isEmpty();
        }
    }

    @Test
    void preservesOutsideVictimFilesWhenWorkDirSwappedToJunctionAcrossAllSyncCallSites(@TempDir Path tempDir)
            throws Exception {
        Path outsideDir = Files.createDirectory(tempDir.resolve("outside-victims"));
        Path validJsTar = tempDir.resolve("valid-messages.tar");
        Files.write(validJsTar, TestTarArchives.singleRegularFile(
                "messages-1.js",
                "var e={\"core.ok\":\"OK\"};export{e as t};".getBytes(StandardCharsets.UTF_8)
        ));
        Path tarStubBin = DockerContainerBridgeTest.createTarStreamingStub(
                tempDir, "valid-js-docker", validJsTar, null);

        List<UiSourceRow> uiWrites = new ArrayList<>();
        UiSyncStore recordingStore = new UiSyncStore(null, null) {
            @Override
            public void upsertRows(List<UiSourceRow> rows, String scope, String version, Map<String, String> seedKo) {
                uiWrites.addAll(rows);
            }
        };
        SonarApiClient noopApi = new SonarApiClient() {
            @Override
            public String fetchVersion() {
                return "26.12";
            }

            @Override
            public Map<String, String> fetchKoMessages() {
                return Map.of();
            }
        };

        // 1) UiSyncTask call site #1: sq-messages-*.js finally cleanup
        Path workUiJs = Files.createDirectory(tempDir.resolve("work-ui-js"));
        List<Path> uiJsVictims = new ArrayList<>();
        DockerContainerBridge uiJsSwapBridge = junctionSwappingBridge(
                workUiJs, tarStubBin, outsideDir, "sq-messages-",
                "/opt/sonarqube/web/js/messages-1.js", uiJsVictims);
        UiSyncTask uiJsTask = new UiSyncTask(uiJsSwapBridge, noopApi, new JsMessagesParserService(), recordingStore);
        assertThatThrownBy(() -> uiJsTask.sync(new SyncContext("26.12", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor must not be a link or non-directory");
        assertThat(uiWrites).isEmpty();
        assertThat(uiJsVictims).hasSize(1);
        assertThat(Files.exists(uiJsVictims.getFirst(), LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(Files.readString(uiJsVictims.getFirst(), StandardCharsets.UTF_8)).isEqualTo("OUTSIDE-VICTIM");

        // 2) UiSyncTask call site #2: sq-app-*.jar finally cleanup (after messages-1.js succeeds normally)
        Path workUiApp = Files.createDirectory(tempDir.resolve("work-ui-app"));
        List<Path> uiAppVictims = new ArrayList<>();
        DockerContainerBridge uiAppSwapBridge = junctionSwappingBridge(
                workUiApp, tarStubBin, outsideDir, "sq-app-",
                null, uiAppVictims);
        UiSyncTask uiAppTask = new UiSyncTask(uiAppSwapBridge, noopApi, new JsMessagesParserService(), recordingStore);
        assertThatThrownBy(() -> uiAppTask.sync(new SyncContext("26.12", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor must not be a link or non-directory");
        assertThat(uiWrites).isEmpty();
        assertThat(uiAppVictims).hasSize(1);
        assertThat(Files.exists(uiAppVictims.getFirst(), LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(Files.readString(uiAppVictims.getFirst(), StandardCharsets.UTF_8)).isEqualTo("OUTSIDE-VICTIM");

        // 3) DashboardsSyncTask call site #3: sq-dash-*.jar finally cleanup
        Path workDash = Files.createDirectory(tempDir.resolve("work-dash"));
        List<Path> dashVictims = new ArrayList<>();
        DockerContainerBridge dashSwapBridge = junctionSwappingBridge(
                workDash, tarStubBin, outsideDir, "sq-dash-",
                "/opt/sonarqube/lib/sonar-application-26.12.jar", dashVictims);
        DashboardsSyncTask dashTask = new DashboardsSyncTask(dashSwapBridge, new ObjectMapper(), recordingStore);
        assertThatThrownBy(() -> dashTask.sync(new SyncContext("26.12", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor must not be a link or non-directory");
        assertThat(uiWrites).isEmpty();
        assertThat(dashVictims).hasSize(1);
        assertThat(Files.exists(dashVictims.getFirst(), LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(Files.readString(dashVictims.getFirst(), StandardCharsets.UTF_8)).isEqualTo("OUTSIDE-VICTIM");

        // 4) IssueTemplatesSyncTask / IssueTemplateTableCallbacks call site #4: sq-tpl-*.jar finally cleanup
        Path workTpl = Files.createDirectory(tempDir.resolve("work-tpl"));
        List<Path> tplVictims = new ArrayList<>();
        DockerContainerBridge tplSwapBridge = junctionSwappingBridge(
                workTpl, tarStubBin, outsideDir, "sq-tpl-",
                "/opt/sonarqube/lib/extensions/sonar-java-plugin-1.jar", tplVictims);
        JdbcTemplate tplDb = initTemplateTable("junction_swap_tpl_db");
        IssueTemplatesSyncTask tplTask = new IssueTemplatesSyncTask(
                tplSwapBridge,
                new AnalyzerTemplateExtractor(new IssueTemplateCompiler()),
                new IncrementalDiffExecutor(JdbcClient.create(tplDb.getDataSource()))
        );
        assertThatThrownBy(() -> tplTask.sync(new SyncContext("26.12", null)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor must not be a link or non-directory");
        assertThat(tplDb.queryForObject("SELECT COUNT(*) FROM issue_msg_template_ko", Integer.class)).isZero();
        assertThat(tplVictims).hasSize(1);
        assertThat(Files.exists(tplVictims.getFirst(), LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(Files.readString(tplVictims.getFirst(), StandardCharsets.UTF_8)).isEqualTo("OUTSIDE-VICTIM");
    }

    private static DockerContainerBridge junctionSwappingBridge(
            Path workDir,
            Path dockerBin,
            Path outsideDir,
            String swapOnPrefix,
            String fixedExecOutput,
            List<Path> createdVictims
    ) {
        L10nAppProperties props = new L10nAppProperties();
        props.setWorkDir(workDir.toString());
        props.setDockerBin(dockerBin.toString());
        props.setSonarContainer("sonarqube");
        return new DockerContainerBridge(props, Duration.ofSeconds(5)) {
            @Override
            public String exec(String shellCmd) {
                if (fixedExecOutput != null) {
                    return fixedExecOutput;
                }
                return shellCmd.contains("messages-")
                        ? "/opt/sonarqube/web/js/messages-1.js"
                        : "/opt/sonarqube/lib/sonar-application-26.12.jar";
            }

            @Override
            public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                Path created = super.createWorkTempFile(prefix, suffix);
                if (swapOnPrefix.equals(prefix)) {
                    Path victim = outsideDir.resolve(created.getFileName());
                    Files.writeString(victim, "OUTSIDE-VICTIM", StandardCharsets.UTF_8);
                    createdVictims.add(victim);
                    Files.delete(created);
                    Files.delete(workDir);
                    try {
                        DockerContainerBridgeTest.createDirectoryLinkOrJunction(workDir, outsideDir);
                    } catch (Exception e) {
                        throw new IOException(e);
                    }
                }
                return created;
            }
        };
    }

    private static void deleteQuietly(Path tempFile) {
        try {
            Files.deleteIfExists(tempFile);
        } catch (IOException ignored) {
            // Test stub cleanup
        }
    }

    private static ContainerBridge singleFileCopyBridge(Path workDir, String listing, Path srcJar) {
        return new ContainerBridge() {
            @Override
            public String exec(String shellCmd) {
                return listing;
            }

            @Override
            public void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException {
                Files.copy(srcJar, dest, StandardCopyOption.REPLACE_EXISTING);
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
    }

    private static JdbcTemplate initTemplateTable(String name) throws IOException {
        DriverManagerDataSource ds = new DriverManagerDataSource("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate tpl = new JdbcTemplate(ds);
        String schema = Files.readString(Path.of("src/main/resources/schema.sql"), StandardCharsets.UTF_8);
        for (String stmt : schema.split(";")) {
            String trimmed = stmt.trim();
            if (!trimmed.isEmpty()) {
                tpl.execute(trimmed);
            }
        }
        return tpl;
    }
}
