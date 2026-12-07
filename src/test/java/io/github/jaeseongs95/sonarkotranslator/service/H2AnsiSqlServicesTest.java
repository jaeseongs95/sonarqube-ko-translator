package io.github.jaeseongs95.sonarkotranslator.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.L10nCacheService;
import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import io.github.jaeseongs95.sonarkotranslator.dom.HtmlRuleDomService;
import io.github.jaeseongs95.sonarkotranslator.seed.IssueTranslationService;
import io.github.jaeseongs95.sonarkotranslator.seed.RuleSegmentService;
import io.github.jaeseongs95.sonarkotranslator.seed.SeedArchiveService;
import io.github.jaeseongs95.sonarkotranslator.seed.SeedDatasetsConfig;
import io.github.jaeseongs95.sonarkotranslator.seed.UiTranslationImportService;
import io.github.jaeseongs95.sonarkotranslator.sync.AnalysisWarningsSyncTask;
import io.github.jaeseongs95.sonarkotranslator.sync.AnalyzerTemplateExtractor;
import io.github.jaeseongs95.sonarkotranslator.sync.ContainerBridge;
import io.github.jaeseongs95.sonarkotranslator.sync.DashboardsSyncTask;
import io.github.jaeseongs95.sonarkotranslator.sync.DockerContainerBridge;
import io.github.jaeseongs95.sonarkotranslator.sync.IncrementalDiffExecutor;
import io.github.jaeseongs95.sonarkotranslator.sync.IssueTemplateCompiler;
import io.github.jaeseongs95.sonarkotranslator.sync.IssueTemplatesSyncTask;
import io.github.jaeseongs95.sonarkotranslator.sync.IssuesSyncTask;
import io.github.jaeseongs95.sonarkotranslator.sync.JdbcSonarIssueSourceReader;
import io.github.jaeseongs95.sonarkotranslator.sync.JdbcSonarRuleSourceReader;
import io.github.jaeseongs95.sonarkotranslator.sync.RestSonarApiClient;
import io.github.jaeseongs95.sonarkotranslator.sync.RulesSyncTask;
import io.github.jaeseongs95.sonarkotranslator.sync.SettingsSyncTask;
import io.github.jaeseongs95.sonarkotranslator.sync.SonarApiClient;
import io.github.jaeseongs95.sonarkotranslator.sync.SyncService;
import io.github.jaeseongs95.sonarkotranslator.sync.UiSyncStore;
import io.github.jaeseongs95.sonarkotranslator.sync.UiSyncTask;
import io.github.jaeseongs95.sonarkotranslator.sync.WarningTemplateExtractor;
import io.github.jaeseongs95.sonarkotranslator.transform.AnalysisWarningsPayloadTransformer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.client.RestClient;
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
    void exercisesCacheSeedAndSyncPipelineOnInMemoryAnsiSql(@TempDir Path tempDir) throws Exception {
        String id = UUID.randomUUID().toString().replace("-", "");
        JdbcTemplate tpl = initSchema("l10n_" + id);
        JdbcClient jdbc = JdbcClient.create(tpl.getDataSource());
        ObjectMapper mapper = new ObjectMapper();
        HtmlRuleDomService domService = new HtmlRuleDomService();
        JsMessagesParserService jsParser = new JsMessagesParserService();

        // 1. Seed & segment services coverage
        UiTranslationImportService uiImportService = new UiTranslationImportService(jdbc, mapper);
        RuleSegmentService ruleSegmentService = new RuleSegmentService(jdbc, tpl, mapper, domService);
        IssueTranslationService issueTranslationService = new IssueTranslationService(jdbc, tpl, mapper);
        SeedDatasetsConfig datasetsConfig = new SeedDatasetsConfig();
        SeedArchiveService seedArchiveService = new SeedArchiveService(List.of(
                datasetsConfig.ruleSeedDataset(jdbc, mapper),
                datasetsConfig.uiSeedDataset(jdbc, mapper),
                datasetsConfig.issueTemplateSeedDataset(jdbc, mapper)
        ));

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
        assertEquals(1, uiImportService.importUi(uiPatchGz));

        Path blankSeedDir = tempDir.resolve("empty-seed");
        Files.createDirectories(blankSeedDir);
        seedArchiveService.importSeed(blankSeedDir);

        tpl.update("""
                INSERT INTO rule_l10n_ko (rule_key, section_key, context_key, language, src_sha256, src_text, status, sonar_version)
                VALUES ('java:S100', '__name__', '', 'java', ?, 'Rule One', 'PENDING', '26.11'),
                       ('java:S100', 'how_to_fix', '', 'java', ?, '<p>Fix <code>x</code></p><pre><code>// Noncompliant</code></pre>', 'PENDING', '26.11')
                """,
                HashUtils.sha256("Rule One"),
                HashUtils.sha256("<p>Fix <code>x</code></p><pre><code>// Noncompliant</code></pre>")
        );
        Path segsGz = tempDir.resolve("segs.jsonl.gz");
        ruleSegmentService.extractRules(segsGz);

        Path transJson = tempDir.resolve("trans.json");
        mapper.writeValue(transJson.toFile(), Map.of(
                HtmlRuleDomService.segmentId("title", "Rule One"), "규칙 1",
                HtmlRuleDomService.segmentId("body", "Fix `x`"), "수정 `x`",
                HtmlRuleDomService.segmentId("comment", "Noncompliant"), "비준수"
        ));
        ruleSegmentService.reconstructRules(transJson);

        Path seedDir = tempDir.resolve("seed");
        String tplRegex = "^Make this MessageDigest a local variable\\.$";
        String badRegex = "[invalid(";
        tpl.update("""
                INSERT INTO issue_msg_ko (rule_key, src_sha256, src_text, ko_text, status, sonar_version)
                VALUES ('java:S9428', ?, 'Make this MessageDigest a local variable.', '이 MessageDigest를 지역 변수로 만드세요.', 'TRANSLATED', '26.11')
                """, HashUtils.sha256("Make this MessageDigest a local variable."));
        tpl.update("""
                INSERT INTO issue_msg_template_ko (rule_key, template_sha256, src_template, match_regex, ko_template, priority, status, sonar_version)
                VALUES ('java:S9428', ?, 'Make this MessageDigest a local variable.', ?, '템플릿 번역', 50, 'TRANSLATED', '26.11'),
                       ('java:BAD', ?, 'Bad regex', ?, '잘못된 정규식', 90, 'TRANSLATED', '26.11'),
                       ('java:UNSAFE', ?, 'Unsafe {0}', ?, '안전하지 않은 $1', 95, 'TRANSLATED', '26.11')
                """,
                HashUtils.sha256("Make this MessageDigest a local variable."), tplRegex,
                HashUtils.sha256("Bad regex"), badRegex,
                HashUtils.sha256("Unsafe {0}"), "^Unsafe (.+?)$");
        Map<String, Integer> exported = seedArchiveService.exportSeed(seedDir);
        assertEquals(1, exported.get("issueTemplates")); // filters out java:BAD and java:UNSAFE
        Map<String, Integer> matchedImported = seedArchiveService.importSeed(seedDir); // MATCHED + prune path
        assertEquals(1, matchedImported.get("issueTemplates"));
        assertEquals(1, tpl.queryForObject("SELECT COUNT(*) FROM issue_msg_template_ko WHERE status='TRANSLATED'", Integer.class));
        assertEquals(0, tpl.queryForObject("SELECT COUNT(*) FROM issue_msg_template_ko WHERE rule_key IN ('java:BAD','java:UNSAFE')", Integer.class));

        // Verify import-seed skips unsafe non-linear or missing-regex rows in an external seed archive
        Path mixedSeedDir = tempDir.resolve("mixed-seed");
        Files.createDirectories(mixedSeedDir);
        String validRow = mapper.writeValueAsString(Map.of(
                "rule_key", "java:S9428",
                "template_sha256", HashUtils.sha256("Make this MessageDigest a local variable."),
                "src_template", "Make this MessageDigest a local variable.",
                "match_regex", tplRegex,
                "ko_template", "템플릿 번역",
                "priority", 50,
                "status", "TRANSLATED",
                "sonar_version", "26.11",
                "rgsn_dttm", "2026-12-01T00:00:00Z",
                "modi_dttm", "2026-12-01T00:00:00Z"
        ));
        String unsafeRow = mapper.writeValueAsString(Map.of(
                "rule_key", "java:UNSAFE",
                "template_sha256", HashUtils.sha256("Unsafe {0}"),
                "src_template", "Unsafe {0}",
                "match_regex", "^Unsafe (.+?)$",
                "ko_template", "안전하지 않은 $1",
                "priority", 95,
                "status", "TRANSLATED",
                "sonar_version", "26.11",
                "rgsn_dttm", "2026-12-01T00:00:00Z",
                "modi_dttm", "2026-12-01T00:00:00Z"
        ));
        String missingRegexRow = mapper.writeValueAsString(Map.of(
                "rule_key", "java:MISSING",
                "template_sha256", HashUtils.sha256("Missing"),
                "src_template", "Missing",
                "ko_template", "누락",
                "status", "TRANSLATED"
        ));
        try (OutputStream os = new GZIPOutputStream(Files.newOutputStream(mixedSeedDir.resolve("issue_msg_template_ko.jsonl.gz")))) {
            os.write((validRow + "\n" + unsafeRow + "\n" + missingRegexRow + "\n").getBytes(StandardCharsets.UTF_8));
        }
        Map<String, Integer> mixedImported = seedArchiveService.importSeed(mixedSeedDir);
        assertEquals(1, mixedImported.get("issueTemplates"));
        assertEquals(0, tpl.queryForObject("SELECT COUNT(*) FROM issue_msg_template_ko WHERE rule_key IN ('java:UNSAFE','java:MISSING')", Integer.class));

        tpl.update("DELETE FROM ui_l10n_ko");
        tpl.update("DELETE FROM rule_l10n_ko");
        tpl.update("DELETE FROM issue_msg_template_ko");
        seedArchiveService.importSeed(seedDir); // NOT MATCHED path (also covers empty prune list)
        assertEquals(4, tpl.queryForObject("SELECT COUNT(*) FROM ui_l10n_ko WHERE status='TRANSLATED'", Integer.class));
        assertEquals(2, tpl.queryForObject("SELECT COUNT(*) FROM rule_l10n_ko WHERE status='TRANSLATED'", Integer.class));
        assertEquals(1, tpl.queryForObject("SELECT COUNT(*) FROM issue_msg_template_ko WHERE status='TRANSLATED'", Integer.class));

        // Re-insert unsafe/invalid rows directly to verify L10nCacheService defense-in-depth filtering
        tpl.update("""
                INSERT INTO issue_msg_template_ko (rule_key, template_sha256, src_template, match_regex, ko_template, priority, status, sonar_version)
                VALUES ('java:BAD', ?, 'Bad regex', ?, '잘못된 정규식', 90, 'TRANSLATED', '26.11'),
                       ('java:UNSAFE', ?, 'Unsafe {0}', ?, '안전하지 않은 $1', 95, 'TRANSLATED', '26.11')
                """,
                HashUtils.sha256("Bad regex"), badRegex,
                HashUtils.sha256("Unsafe {0}"), "^Unsafe (.+?)$");

        // 2. L10nCacheService coverage (rules, dashboards, uiMessages, issueMessages, templates)
        L10nCacheService cache = new L10nCacheService(jdbc);
        cache.onReady();
        CacheSnapshot snap1 = cache.snapshot();
        assertEquals("규칙 1", snap1.ruleNames().get("java:S100"));
        assertEquals("확인", snap1.uiMessages().get("core.ok"));
        assertEquals("프론트엔드", snap1.uiMessages().get("fe.only"));
        assertEquals("설정 A", snap1.uiMessages().get("property.a.name"));
        assertEquals("대시보드1", snap1.dashboards().get("dashboard.d1.name"));
        assertFalse(snap1.uiMessages().containsKey("dashboard.d1.name"));
        assertFalse(snap1.issueTemplates().containsKey("java:UNSAFE"));
        assertFalse(snap1.issueTemplates().containsKey("java:BAD"));
        assertTrue(snap1.issueTemplates().containsKey("java:S9428"));
        assertFalse(cache.reload(false));
        cache.scheduledReload();

        JdbcClient brokenJdbc = mock(JdbcClient.class);
        when(brokenJdbc.sql(anyString())).thenThrow(new IllegalStateException("db down"));
        L10nCacheService failingCache = new L10nCacheService(brokenJdbc);
        failingCache.onReady();
        assertTrue(failingCache.snapshot().isEmpty());
        failingCache.scheduledReload();
        assertTrue(failingCache.snapshot().isEmpty());
        assertThrows(IllegalStateException.class, () -> failingCache.reload(true));

        // 4. Sync package full DIP flow (fake ContainerBridge + RestSonarApiClient + JdbcSonarRuleSourceReader + SyncTasks)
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
                byte[] b = "{\"messages\":{\"core.ok\":\"확인\",\"property.category.Known\":\"알려짐\"}}".getBytes(StandardCharsets.UTF_8);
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
                st.execute("CREATE TABLE issues (kee VARCHAR(50), rule_uuid VARCHAR(50), message VARCHAR(1000))");
                st.execute("INSERT INTO rules VALUES ('u1','java','S100','java','New Rule','READY'), ('u2','java','S999','java','Removed','REMOVED')");
                st.execute("INSERT INTO rule_desc_sections VALUES ('u1','root_cause','','<p>Body</p>'), ('u_missing','root_cause','','<p>Skip</p>')");
                st.execute("INSERT INTO issues VALUES ('i1','u1','Rename field \"FOO\" carefully.'), ('i2','u_missing','Ignore missing rule')");
            }

            Path workDir = tempDir.resolve("work");
            Path mockJs = tempDir.resolve("messages-1.js");
            Files.writeString(mockJs, "var e={\"core.ok\":\"OK\",\"new.ui\":\"Hello\"};export{e as t};");
            Path mockAppJar = tempDir.resolve("sonar-app.jar");
            try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(mockAppJar))) {
                Properties cp = new Properties();
                cp.setProperty("core.ok", "OK");
                cp.setProperty("core.only", "Core Only");
                cp.setProperty("property.a.name", "Setting A");
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                cp.store(baos, "core");
                jos.putNextEntry(new JarEntry("org/sonar/l10n/core.properties"));
                jos.write(baos.toByteArray());
                jos.closeEntry();

                Properties bp = new Properties();
                bp.setProperty("property.category.security.bitbucket", "Bitbucket");
                ByteArrayOutputStream bbaos = new ByteArrayOutputStream();
                bp.store(bbaos, "authbitbucket");
                jos.putNextEntry(new JarEntry("org/sonar/l10n/authbitbucket.properties"));
                jos.write(bbaos.toByteArray());
                jos.closeEntry();

                String dashPayload = """
                        {"key":"d1","name":"Dash One","description":"Desc","layout":"{\\"children\\":[{\\"key\\":\\"c1\\",\\"name\\":\\"SecName\\",\\"description\\":\\"SecDesc\\"}]}"}""";
                jos.putNextEntry(new JarEntry("dashboards/builtins/d1.json"));
                jos.write(dashPayload.getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();

                jos.putNextEntry(new JarEntry("dashboards/builtins/manifest.json"));
                jos.write("{}".getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();

                jos.putNextEntry(new JarEntry("dashboards/builtins/d_empty.json"));
                jos.write("{\"key\":\"\",\"name\":\"Skip\"}".getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();

                jos.putNextEntry(new JarEntry("dashboards/builtins/d_nolayout.json"));
                jos.write("{\"key\":\"d2\",\"name\":\"\",\"description\":\"\"}".getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();

                jos.putNextEntry(new JarEntry("dashboards/builtins/d_emptysec.json"));
                jos.write("{\"key\":\"d3\",\"name\":\"D3\",\"layout\":\"{\\\"children\\\":[{\\\"key\\\":\\\"\\\"}]}\"}".getBytes(StandardCharsets.UTF_8));
                jos.closeEntry();
            }
            Path mockJavaPluginJar = tempDir.resolve("sonar-java-plugin-8.46.jar");
            try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(mockJavaPluginJar))) {
                byte[] chk = java.lang.classfile.ClassFile.of().build(
                        java.lang.constant.ClassDesc.of("org.sonar.java.checks.DemoCheck"),
                        cb -> {
                            cb.with(java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute.of(
                                    java.lang.classfile.Annotation.of(
                                            java.lang.constant.ClassDesc.ofDescriptor("Lorg/sonar/check/Rule;"),
                                            java.lang.classfile.AnnotationElement.of("key",
                                                    java.lang.classfile.AnnotationValue.ofString("S100"))
                                    )
                            ));
                            cb.withField("MESSAGE", java.lang.constant.ClassDesc.of("java.lang.String"), fb -> fb
                                    .withFlags(java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_STATIC | java.lang.classfile.ClassFile.ACC_FINAL)
                                    .with(java.lang.classfile.attribute.ConstantValueAttribute.of("Rename field \"%s\" carefully.")));
                            cb.withMethod("warn", java.lang.constant.MethodTypeDesc.of(java.lang.constant.ClassDesc.ofDescriptor("V")), java.lang.classfile.ClassFile.ACC_PUBLIC, mb -> mb
                                    .withCode(code -> {
                                        code.aconst_null();
                                        code.ldc("Synthetic analysis warning message for '%s'.");
                                        code.invokeinterface(
                                                java.lang.constant.ClassDesc.of("org.sonar.api.notifications.AnalysisWarnings"),
                                                "addUnique",
                                                java.lang.constant.MethodTypeDesc.of(
                                                        java.lang.constant.ClassDesc.ofDescriptor("V"),
                                                        java.lang.constant.ClassDesc.of("java.lang.String"))
                                        );
                                        code.return_();
                                    }));
                        });
                jos.putNextEntry(new JarEntry("org/sonar/java/checks/DemoCheck.class"));
                jos.write(chk);
                jos.closeEntry();
            }
            Path settingsFile = tempDir.resolve("settings.json");
            Files.writeString(settingsFile, "[{\"key\":\"s1\",\"category\":\"General\",\"name\":\"Set 1\",\"description\":\"Desc 1\"},{\"key\":\"s1\",\"category\":\"\",\"name\":\"Dup\",\"description\":\"Dup\"},{\"key\":\"s2\",\"category\":\"Known\",\"name\":\"\",\"description\":\"\"}]");

            L10nAppProperties syncProps = new L10nAppProperties();
            syncProps.setApiUrl("http://127.0.0.1:" + apiPort);
            syncProps.setSonarDbUrl(srcDbUrl);
            syncProps.setSonarDbUsername("sa");
            syncProps.setSonarDbPassword("");
            syncProps.setWorkDir(workDir.toString());

            DefaultListableBeanFactory beanFactory = new DefaultListableBeanFactory();
            beanFactory.registerSingleton("restClientBuilder", RestClient.builder());
            ObjectProvider<RestClient.Builder> emptyBuilderProvider = beanFactory.getBeanProvider(RestClient.Builder.class);

            DockerContainerBridge realBridge = new DockerContainerBridge(syncProps);
            ContainerBridge fakeBridge = new ContainerBridge() {
                @Override
                public String exec(String shellCmd) {
                    if (shellCmd.contains("sonar-scanner-engine")) {
                        return "/opt/sq/sonar-java-plugin-8.46.jar\n\n";
                    }
                    if (shellCmd.contains("extensions/")) {
                        return "/opt/sq/sonar-java-plugin-8.46.jar\n/opt/sq/sonar-unknown-plugin.jar\n";
                    }
                    return shellCmd.contains("messages-") ? "/opt/sq/messages-1.js" : "/opt/sq/sonar-app.jar";
                }

                @Override
                public void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException {
                    Path src = containerPath.contains("messages-") ? mockJs
                            : containerPath.contains("sonar-java-plugin") ? mockJavaPluginJar : mockAppJar;
                    Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);
                }

                @Override
                public Path createWorkTempFile(String prefix, String suffix) throws IOException {
                    return realBridge.createWorkTempFile(prefix, suffix);
                }

                @Override
                public void deleteWorkTempFile(Path tempFile) {
                    realBridge.deleteWorkTempFile(tempFile);
                }
            };

            SonarApiClient apiClient = new RestSonarApiClient(syncProps, mapper, emptyBuilderProvider);
            JdbcSonarRuleSourceReader ruleReader = new JdbcSonarRuleSourceReader(syncProps);
            JdbcSonarIssueSourceReader issueReader = new JdbcSonarIssueSourceReader(syncProps);
            IssueTemplateCompiler tplCompiler = new IssueTemplateCompiler();
            AnalyzerTemplateExtractor templateExtractor = new AnalyzerTemplateExtractor(tplCompiler);
            WarningTemplateExtractor warningExtractor = new WarningTemplateExtractor(tplCompiler);
            IncrementalDiffExecutor diffExecutor = new IncrementalDiffExecutor(jdbc);
            UiSyncStore syncStore = new UiSyncStore(jdbc, diffExecutor);
            SyncService sync = new SyncService(
                    apiClient,
                    List.of(
                            new RulesSyncTask(ruleReader, diffExecutor),
                            new IssuesSyncTask(issueReader, diffExecutor),
                            new IssueTemplatesSyncTask(fakeBridge, templateExtractor, diffExecutor),
                            new AnalysisWarningsSyncTask(fakeBridge, warningExtractor, diffExecutor),
                            new DashboardsSyncTask(fakeBridge, mapper, syncStore),
                            new SettingsSyncTask(apiClient, mapper, syncStore),
                            new UiSyncTask(fakeBridge, apiClient, jsParser, syncStore)
                    )
            );

            sync.syncAll("all", settingsFile.toString());
            sync.syncAll("warnings", null);
            sync.syncAll("issue-templates", null);
            assertEquals(
                    "UI_CORE",
                    tpl.queryForObject("SELECT source_type FROM ui_l10n_ko WHERE msg_key = 'core.only'", String.class)
            );
            assertEquals(
                    "UI_CORE",
                    tpl.queryForObject("SELECT source_type FROM ui_l10n_ko WHERE msg_key = 'property.category.security.bitbucket'", String.class)
            );
            assertEquals(
                    "SETTING",
                    tpl.queryForObject("SELECT source_type FROM ui_l10n_ko WHERE msg_key = 'property.a.name'", String.class)
            );
            assertEquals(
                    16,
                    tpl.queryForObject(
                            "SELECT COUNT(*) FROM issue_msg_template_ko WHERE rule_key = ? AND status = 'PENDING'",
                            Integer.class,
                            AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY
                    )
            );
            assertTrue(Files.isDirectory(workDir));

            Path extractedIssues = tempDir.resolve("issues_ext.jsonl.gz");
            assertTrue(issueTranslationService.extractIssues(extractedIssues) >= 2);
            Path translatedIssues = tempDir.resolve("issues_ko.json");
            String msgHash = HashUtils.sha256("Rename field \"FOO\" carefully.");
            String tplHash = HashUtils.sha256("Rename field \"{0}\" carefully.");
            mapper.writeValue(translatedIssues.toFile(), Map.of(
                    "issue:java:S100|" + msgHash, "\"FOO\" 필드의 이름을 주의해서 변경하세요.",
                    "tpl:java:S100|" + tplHash, "\"$1\" 필드의 이름을 주의해서 변경하세요.",
                    "issue:blank", "   ",
                    "issue:no_sep", "val",
                    "issue:|missing_rule", "val",
                    "issue:missing_sha|", "val",
                    "other:ignored", "skip"
            ));
            assertTrue(issueTranslationService.importIssues(translatedIssues) >= 2);

            // Second sync pass: NEEDS_UPDATE + DEPRECATED
            Files.writeString(mockJs, "var e={\"core.ok\":\"OK changed\",\"other.fe\":\"X\"};export{e as t};");
            try (var conn = DriverManager.getConnection(srcDbUrl, "sa", "");
                 Statement st = conn.createStatement()) {
                st.execute("UPDATE rules SET name = 'Updated Rule' WHERE uuid = 'u1'");
                st.execute("DELETE FROM rule_desc_sections WHERE rule_uuid = 'u1'");
            }
            sync.syncAll("all", null);
            assertEquals(3, tpl.queryForObject("SELECT COUNT(*) FROM ui_l10n_ko WHERE status='DEPRECATED'", Integer.class));
            assertEquals(2, tpl.queryForObject("SELECT COUNT(*) FROM rule_l10n_ko WHERE status='DEPRECATED'", Integer.class));

            // Third sync pass: reactivate deprecated entries & scope dispatch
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

            // Exercise issue message and template deprecation/reactivation lifecycle
            try (var conn = DriverManager.getConnection(srcDbUrl, "sa", "");
                 Statement st = conn.createStatement()) {
                st.execute("DELETE FROM issues WHERE kee = 'i1'");
            }
            sync.syncAll("issues", null);
            assertEquals(2, tpl.queryForObject("SELECT COUNT(*) FROM issue_msg_ko WHERE status='DEPRECATED'", Integer.class));

            try (var conn = DriverManager.getConnection(srcDbUrl, "sa", "");
                 Statement st = conn.createStatement()) {
                st.execute("INSERT INTO issues VALUES ('i1','u1','Rename field \"FOO\" carefully.')");
            }
            sync.syncAll("issues", null);
            assertEquals(1, tpl.queryForObject("SELECT COUNT(*) FROM issue_msg_ko WHERE status='TRANSLATED'", Integer.class));

            tpl.update("UPDATE issue_msg_template_ko SET status = 'DEPRECATED' WHERE rule_key = 'java:S100'");
            sync.syncAll("issue-templates", null);
            assertEquals(1, tpl.queryForObject(
                    "SELECT COUNT(*) FROM issue_msg_template_ko WHERE rule_key = 'java:S100' AND status = 'TRANSLATED'",
                    Integer.class
            ));

            // DockerContainerBridge path resolution and process execution branches
            String absDocker = tempDir.resolve("docker").toAbsolutePath().toString();
            syncProps.setDockerBin(absDocker);
            assertEquals(Path.of(absDocker).normalize().toString(), realBridge.resolveDockerBin());
            syncProps.setDockerBin("relative/docker");
            assertThrows(IllegalArgumentException.class, realBridge::resolveDockerBin);

            boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
            Path sampleTar = tempDir.resolve("sample-single.tar").toAbsolutePath();
            Files.write(sampleTar, buildMinimalSingleFileTar("a", "tar-ok".getBytes(StandardCharsets.UTF_8)));
            Path okDocker = tempDir.resolve(isWindows ? "fake-docker-ok.cmd" : "fake-docker-ok.sh").toAbsolutePath();
            Path failDocker = tempDir.resolve(isWindows ? "fake-docker-fail.cmd" : "fake-docker-fail.sh").toAbsolutePath();
            Files.writeString(okDocker, isWindows
                    ? "@if \"%1\"==\"cp\" (powershell -NoProfile -Command \"[Console]::OpenStandardOutput().Write([IO.File]::ReadAllBytes('" + sampleTar + "'),0," + Files.size(sampleTar) + ")\") else (@echo docker-ok)\r\n"
                    : "#!/bin/sh\nif [ \"$1\" = \"cp\" ]; then cat '" + sampleTar + "'; else echo docker-ok; fi\n");
            Files.writeString(failDocker, isWindows ? "@echo docker-fail 1>&2\r\n@exit /b 1\r\n" : "#!/bin/sh\necho docker-fail >&2\nexit 1\n");
            if (!isWindows) {
                okDocker.toFile().setExecutable(true);
                failDocker.toFile().setExecutable(true);
            }
            syncProps.setDockerBin(okDocker.toString());
            assertTrue(realBridge.exec("echo hi").contains("docker-ok"));
            Path copiedInWork = workDir.resolve("copied-b.txt");
            realBridge.copyFromContainer("/a", copiedInWork);
            assertEquals("tar-ok", Files.readString(copiedInWork, StandardCharsets.UTF_8));

            syncProps.setDockerBin(failDocker.toString());
            assertThrows(IllegalStateException.class, () -> realBridge.exec("echo hi"));
            assertThrows(IllegalStateException.class, () -> realBridge.copyFromContainer("/a", workDir.resolve("copied-fail.txt")));
        } finally {
            apiServer.stop(0);
        }
    }

    private static byte[] buildMinimalSingleFileTar(String name, byte[] payload) {
        int paddedPayload = ((payload.length + 511) / 512) * 512;
        byte[] tar = new byte[512 + paddedPayload + 1024];
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
        System.arraycopy(nameBytes, 0, tar, 0, Math.min(nameBytes.length, 100));
        writeOctalField(tar, 100, 8, 0644);
        writeOctalField(tar, 108, 8, 0);
        writeOctalField(tar, 116, 8, 0);
        writeOctalField(tar, 124, 12, payload.length);
        writeOctalField(tar, 136, 12, 0);
        for (int i = 148; i < 156; i++) {
            tar[i] = (byte) ' ';
        }
        tar[156] = (byte) '0';
        byte[] magic = "ustar\00000".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, tar, 257, magic.length);
        long sum = 0;
        for (int i = 0; i < 512; i++) {
            sum += (tar[i] & 0xFF);
        }
        writeOctalField(tar, 148, 7, sum);
        tar[155] = (byte) ' ';
        System.arraycopy(payload, 0, tar, 512, payload.length);
        return tar;
    }

    private static void writeOctalField(byte[] buf, int offset, int len, long value) {
        String oct = Long.toOctalString(value);
        int pad = len - 1 - oct.length();
        for (int i = 0; i < pad; i++) {
            buf[offset + i] = (byte) '0';
        }
        byte[] digits = oct.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(digits, 0, buf, offset + Math.max(0, pad), digits.length);
        buf[offset + len - 1] = 0;
    }
}
