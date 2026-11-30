package io.github.jaeseongs95.sonarkotranslator.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import io.github.jaeseongs95.sonarkotranslator.service.L10nCacheService.CacheSnapshot;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.ObjectMapper;

class H2AnsiSqlServicesTest {

    private static JdbcTemplate initSchema(String dbName) throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:" + dbName + ";DB_CLOSE_DELAY=-1", "sa", ""
        );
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

    @Test
    void exercisesCacheSeedPluginJarAndSyncOnInMemoryAnsiSql(@TempDir Path tempDir) throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        JdbcTemplate tpl = initSchema("l10n_" + id);
        JdbcClient jdbc = JdbcClient.create(tpl.getDataSource());
        ObjectMapper mapper = new ObjectMapper();
        HtmlRuleDomService domService = new HtmlRuleDomService();
        JsMessagesParserService jsParser = new JsMessagesParserService();

        // 1. Seed & PluginJarBuilder coverage
        SeedService seedService = new SeedService(jdbc, tpl, mapper, domService);
        tpl.update("""
                INSERT INTO ui_l10n_ko (msg_key, source_type, category, src_sha256, src_text, ko_text, status, sonar_version)
                VALUES ('core.ok', 'UI_CORE', 'core', ?, 'OK', '확인', 'TRANSLATED', '26.11'),
                       ('fe.only', 'UI_FRONTEND', 'fe', ?, 'Frontend', '프론트엔드', 'TRANSLATED', '26.11'),
                       ('property.a.name', 'SETTING', 'general', ?, 'Setting A', '', 'PENDING', '26.11'),
                       ('dashboard.d1.name', 'DASHBOARD', 'd1', ?, 'Dash One', '대시보드1', 'TRANSLATED', '26.11')
                """,
                HashUtils.sha256("OK"),
                HashUtils.sha256("Frontend"),
                HashUtils.sha256("Setting A"),
                HashUtils.sha256("Dash One")
        );
        Path uiPatchGz = tempDir.resolve("ui_patch.json.gz");
        try (OutputStream os = new GZIPOutputStream(Files.newOutputStream(uiPatchGz))) {
            os.write(mapper.writeValueAsBytes(Map.of("property.a.name", "설정 A", "ignored.blank", "   ")));
        }
        seedService.importUi(uiPatchGz);

        Path blankSeedDir = tempDir.resolve("empty-seed");
        Files.createDirectories(blankSeedDir);
        seedService.importSeed(blankSeedDir);

        tpl.update("""
                INSERT INTO rule_l10n_ko (rule_key, section_key, context_key, language, src_sha256, src_text, status, sonar_version)
                VALUES ('java:S100', '__name__', '', 'java', ?, 'Rule One', 'PENDING', '26.11'),
                       ('java:S100', 'how_to_fix', '', 'java', ?, '<p>Fix <code>x</code></p><pre><code>// Noncompliant</code></pre>', 'PENDING', '26.11')
                """,
                HashUtils.sha256("Rule One"),
                HashUtils.sha256("<p>Fix <code>x</code></p><pre><code>// Noncompliant</code></pre>")
        );
        Path segsGz = tempDir.resolve("segs.jsonl.gz");
        seedService.extractRules(segsGz);

        Path transJson = tempDir.resolve("trans.json");
        mapper.writeValue(transJson.toFile(), Map.of(
                HtmlRuleDomService.segmentId("title", "Rule One"), "규칙 1",
                HtmlRuleDomService.segmentId("body", "Fix `x`"), "수정 `x`",
                HtmlRuleDomService.segmentId("comment", "Noncompliant"), "비준수"
        ));
        seedService.reconstructRules(transJson);

        Path seedDir = tempDir.resolve("seed");
        seedService.exportSeed(seedDir);
        seedService.importSeed(seedDir); // MATCHED path
        tpl.update("DELETE FROM ui_l10n_ko");
        tpl.update("DELETE FROM rule_l10n_ko");
        seedService.importSeed(seedDir); // NOT MATCHED path
        assertEquals(4, tpl.queryForObject("SELECT COUNT(*) FROM ui_l10n_ko WHERE status='TRANSLATED'", Integer.class));
        assertEquals(2, tpl.queryForObject("SELECT COUNT(*) FROM rule_l10n_ko WHERE status='TRANSLATED'", Integer.class));

        // 2. PluginJarBuilderService coverage (with overlapping core key)
        Path origJar = tempDir.resolve("orig.jar");
        Path targetJar = tempDir.resolve("out.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(origJar))) {
            jos.putNextEntry(new JarEntry("META-INF/"));
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
            jos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
            Properties p = new Properties();
            p.setProperty("property.a.name", "Old A");
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            p.store(baos, "orig");
            jos.putNextEntry(new JarEntry("org/sonar/l10n/core_ko.properties"));
            jos.write(baos.toByteArray());
            jos.closeEntry();
        }
        L10nAppProperties jarProps = new L10nAppProperties();
        jarProps.setOrigJarPath(origJar.toString());
        jarProps.setTargetJarPath(targetJar.toString());
        PluginJarBuilderService jarBuilder = new PluginJarBuilderService(jarProps, jdbc);
        jarBuilder.buildJar(null, null);
        try (JarFile jf = new JarFile(targetJar.toFile())) {
            Properties koCore = new Properties();
            koCore.load(jf.getInputStream(jf.getJarEntry("org/sonar/l10n/core_ko.properties")));
            assertEquals("확인", koCore.getProperty("core.ok"));
            assertEquals("설정 A", koCore.getProperty("property.a.name"));
        }

        Path noCoreJar = tempDir.resolve("nocore.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(noCoreJar))) {
            jos.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
            jos.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            jos.closeEntry();
        }
        jarBuilder.buildJar(noCoreJar.toString(), tempDir.resolve("nocore-out.jar").toString());

        // 3. L10nCacheService coverage (including ready/scheduled + error catches)
        L10nCacheService cache = new L10nCacheService(jdbc);
        cache.onReady();
        CacheSnapshot snap1 = cache.snapshot();
        assertEquals("규칙 1", snap1.ruleNames().get("java:S100"));
        assertFalse(cache.reload(false));
        cache.scheduledReload();

        JdbcClient brokenJdbc = mock(JdbcClient.class);
        when(brokenJdbc.sql(anyString())).thenThrow(new IllegalStateException("db down"));
        L10nCacheService failingCache = new L10nCacheService(brokenJdbc);
        failingCache.onReady();
        failingCache.scheduledReload();

        // 4. SyncService full flow (mock HTTP server + second H2 Sonar DB + local app artifacts)
        HttpServer apiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            apiServer.createContext("/api/system/status", ex -> {
                byte[] b = "{\"status\":\"UP\",\"version\":\"26.11\"}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            });
            apiServer.createContext("/api/l10n/index", ex -> {
                byte[] b = "{\"messages\":{\"core.ok\":\"확인\"}}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream os = ex.getResponseBody()) {
                    os.write(b);
                }
            });
            apiServer.start();
            int apiPort = apiServer.getAddress().getPort();

            String srcDbUrl = "jdbc:h2:mem:sonarsrc_" + id + ";DB_CLOSE_DELAY=-1";
            try (var conn = DriverManager.getConnection(srcDbUrl, "sa", "");
                 Statement st = conn.createStatement()) {
                st.execute("CREATE TABLE rules (uuid VARCHAR(50), plugin_name VARCHAR(50), plugin_rule_key VARCHAR(50), language VARCHAR(20), name VARCHAR(200), status VARCHAR(20))");
                st.execute("CREATE TABLE rule_desc_sections (rule_uuid VARCHAR(50), kee VARCHAR(50), context_key VARCHAR(50), content VARCHAR(1000))");
                st.execute("INSERT INTO rules VALUES ('u1','java','S100','java','New Rule','READY'), ('u2','java','S999','java','Removed','REMOVED')");
                st.execute("INSERT INTO rule_desc_sections VALUES ('u1','root_cause','','<p>Body</p>'), ('u_missing','root_cause','','<p>Skip</p>')");
            }

            Path workDir = tempDir.resolve("work");
            Path mockJs = tempDir.resolve("messages-1.js");
            Files.writeString(mockJs, "var e={\"core.ok\":\"OK\",\"new.ui\":\"Hello\"};export{e as t};");
            Path mockAppJar = tempDir.resolve("sonar-app.jar");
            try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(mockAppJar))) {
                Properties cp = new Properties();
                cp.setProperty("core.ok", "OK");
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                cp.store(baos, "core");
                jos.putNextEntry(new JarEntry("org/sonar/l10n/core.properties"));
                jos.write(baos.toByteArray());
                jos.closeEntry();

                String dashPayload = """
                        {"key":"d1","name":"Dash One","description":"Desc","layout":"{\\"children\\":[{\\"key\\":\\"c1\\",\\"name\\":\\"SecName\\",\\"description\\":\\"SecDesc\\"}]}"}""";
                jos.putNextEntry(new JarEntry("dashboards/builtins/d1.json"));
                jos.write(dashPayload.getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();

                jos.putNextEntry(new JarEntry("dashboards/builtins/manifest.json"));
                jos.write("{}".getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
            Path settingsFile = tempDir.resolve("settings.json");
            Files.writeString(settingsFile, "[{\"key\":\"s1\",\"category\":\"General\",\"name\":\"Set 1\",\"description\":\"Desc 1\"}]");

            L10nAppProperties syncProps = new L10nAppProperties();
            syncProps.setApiUrl("http://127.0.0.1:" + apiPort);
            syncProps.setSonarDbUrl(srcDbUrl);
            syncProps.setSonarDbUsername("sa");
            syncProps.setSonarDbPassword("");
            String absDocker = tempDir.resolve("docker").toAbsolutePath().toString();
            syncProps.setWorkDir(workDir.toString());
            syncProps.setDockerBin(absDocker);

            SyncService sync = new SyncService(syncProps, jdbc, mapper, jsParser) {
                @Override
                String dockerExec(String shellCmd) {
                    return shellCmd.contains("messages-") ? "/opt/sq/messages-1.js" : "/opt/sq/sonar-app.jar";
                }

                @Override
                void dockerCp(String containerPath, Path dest) throws java.io.IOException {
                    Files.copy(containerPath.contains("messages-") ? mockJs : mockAppJar, dest,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            };

            sync.syncAll("all", settingsFile.toString());
            assertTrue(Files.isDirectory(workDir));
            assertEquals(Path.of(absDocker).normalize().toString(), sync.resolveDockerBin());
            syncProps.setDockerBin("relative/docker");
            assertThrows(IllegalArgumentException.class, sync::resolveDockerBin);

            // Second sync pass: trigger source change (NEEDS_UPDATE), deprecation, and reactivation
            Files.writeString(mockJs, "var e={\"core.ok\":\"OK changed\",\"other.fe\":\"X\"};export{e as t};");
            try (var conn = DriverManager.getConnection(srcDbUrl, "sa", "");
                 Statement st = conn.createStatement()) {
                st.execute("UPDATE rules SET name = 'Updated Rule' WHERE uuid = 'u1'");
                st.execute("DELETE FROM rule_desc_sections WHERE rule_uuid = 'u1'");
            }
            sync.syncAll("all", null);
            assertEquals(3, tpl.queryForObject("SELECT COUNT(*) FROM ui_l10n_ko WHERE status='DEPRECATED'", Integer.class));
            assertEquals(2, tpl.queryForObject("SELECT COUNT(*) FROM rule_l10n_ko WHERE status='DEPRECATED'", Integer.class));

            // Third sync pass: reactivate deprecated root_cause and new.ui
            Files.writeString(mockJs, "var e={\"core.ok\":\"OK changed\",\"other.fe\":\"X\",\"new.ui\":\"Hello\"};export{e as t};");
            try (var conn = DriverManager.getConnection(srcDbUrl, "sa", "");
                 Statement st = conn.createStatement()) {
                st.execute("INSERT INTO rule_desc_sections VALUES ('u1','root_cause','','<p>Body</p>')");
            }
            sync.syncAll("ui", null);
            sync.syncAll("dashboards", null);
            sync.syncAll("rules", null);
            sync.syncAll("settings", tempDir.resolve("nonexistent.json").toString());
            assertEquals(2, tpl.queryForObject("SELECT COUNT(*) FROM ui_l10n_ko WHERE status='DEPRECATED'", Integer.class));
            assertEquals(1, tpl.queryForObject("SELECT COUNT(*) FROM rule_l10n_ko WHERE status='DEPRECATED'", Integer.class));

            SyncService rawSync = new SyncService(syncProps, jdbc, mapper, jsParser);
            boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
            Path okDocker = tempDir.resolve(isWindows ? "fake-docker-ok.cmd" : "fake-docker-ok.sh").toAbsolutePath();
            Path failDocker = tempDir.resolve(isWindows ? "fake-docker-fail.cmd" : "fake-docker-fail.sh").toAbsolutePath();
            Files.writeString(okDocker, isWindows ? "@echo docker-ok\r\n" : "#!/bin/sh\necho docker-ok\n");
            Files.writeString(failDocker, isWindows ? "@echo docker-fail\r\n@exit /b 1\r\n" : "#!/bin/sh\necho docker-fail\nexit 1\n");
            if (!isWindows) {
                okDocker.toFile().setExecutable(true);
                failDocker.toFile().setExecutable(true);
            }
            syncProps.setDockerBin(okDocker.toString());
            assertTrue(rawSync.dockerExec("echo hi").contains("docker-ok"));
            rawSync.dockerCp("/a", tempDir.resolve("b"));

            syncProps.setDockerBin(failDocker.toString());
            assertThrows(IllegalStateException.class, () -> rawSync.dockerExec("echo hi"));
            assertThrows(IllegalStateException.class, () -> rawSync.dockerCp("/a", tempDir.resolve("b")));
        } finally {
            apiServer.stop(0);
        }
    }
}
