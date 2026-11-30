package io.github.jaeseongs95.sonarkotranslator.service;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Incremental source synchronizer using ANSI SQL and src_sha256 comparison.
 * Tracks rgsn_dttm (registration) and modi_dttm (modification) without overwriting existing ko_text unless src_sha256 changes.
 */
@Service
public class SyncService {

    private static final Pattern HANGUL = Pattern.compile("[가-힣]");

    private final L10nAppProperties props;
    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;
    private final JsMessagesParserService jsMessagesParser;
    private final RestClient restClient;

    public SyncService(
            L10nAppProperties props,
            JdbcClient jdbc,
            ObjectMapper objectMapper,
            JsMessagesParserService jsMessagesParser
    ) {
        this.props = props;
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
        this.jsMessagesParser = jsMessagesParser;
        this.restClient = RestClient.builder().baseUrl(props.getApiUrl()).build();
    }

    public record UiSourceRow(String msgKey, String sourceType, String category, String srcText) {
    }

    public void syncAll(String scope, String settingsJsonPath) throws Exception {
        String version = fetchSonarVersion();
        System.out.println("SonarQube version: " + version);
        if ("all".equals(scope) || "ui".equals(scope)) {
            syncUi(version);
        }
        if (("all".equals(scope) || "settings".equals(scope)) && settingsJsonPath != null && Files.exists(Path.of(settingsJsonPath))) {
            syncSettings(version, Path.of(settingsJsonPath));
        }
        if ("all".equals(scope) || "dashboards".equals(scope)) {
            syncDashboards(version);
        }
        if ("all".equals(scope) || "rules".equals(scope)) {
            syncRules(version);
        }
    }

    private String fetchSonarVersion() {
        String raw = restClient.get().uri("/api/system/status").retrieve().body(String.class);
        return objectMapper.readTree(raw).path("version").asString("unknown");
    }

    private Map<String, String> fetchKoApiMessages() {
        String raw = restClient.get().uri("/api/l10n/index?locale=ko").retrieve().body(String.class);
        JsonNode msgs = objectMapper.readTree(raw).path("messages");
        Map<String, String> out = new HashMap<>();
        for (var entry : msgs.properties()) {
            out.put(entry.getKey(), entry.getValue().asString(""));
        }
        return out;
    }

    private void syncUi(String version) throws Exception {
        String jsPath = dockerExec("ls /opt/sonarqube/web/js/messages-*.js | head -n 1").trim();
        Path tmpJs = createWorkTempFile("sq-messages-", ".js");
        try {
            dockerCp(jsPath, tmpJs);
            Map<String, String> jsMsgs = jsMessagesParser.parseMessagesBundle(Files.readString(tmpJs, StandardCharsets.UTF_8));
            Map<String, String> koApi = fetchKoApiMessages();
            Set<String> coreKeys = readCorePropertyKeysFromContainer();

            List<UiSourceRow> rows = new ArrayList<>();
            jsMsgs.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(e -> {
                String k = e.getKey();
                String stype = coreKeys.contains(k) ? "UI_CORE" : "UI_FRONTEND";
                String cat = k.contains(".") ? k.substring(0, k.indexOf('.')) : k;
                rows.add(new UiSourceRow(k, stype, cat, e.getValue()));
            });
            upsertUiRows(rows, "UI", version, koApi);
        } finally {
            Files.deleteIfExists(tmpJs);
        }
    }

    private Set<String> readCorePropertyKeysFromContainer() throws Exception {
        String appJar = dockerExec("ls /opt/sonarqube/lib/sonar-application-*.jar | head -n 1").trim();
        Path tmpJar = createWorkTempFile("sq-app-", ".jar");
        try {
            dockerCp(appJar, tmpJar);
            Properties p = new Properties();
            try (JarFile jf = new JarFile(tmpJar.toFile())) {
                JarEntry entry = jf.getJarEntry("org/sonar/l10n/core.properties");
                if (entry != null) {
                    try (InputStream is = jf.getInputStream(entry)) {
                        p.load(is);
                    }
                }
            }
            return p.stringPropertyNames();
        } finally {
            Files.deleteIfExists(tmpJar);
        }
    }

    private void syncSettings(String version, Path settingsJson) throws Exception {
        JsonNode arr = objectMapper.readTree(Files.readString(settingsJson, StandardCharsets.UTF_8));
        Map<String, String> koApi = fetchKoApiMessages();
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
        upsertUiRows(rows, "SETTING", version, koApi);
    }

    private void syncDashboards(String version) throws Exception {
        String appJar = dockerExec("ls /opt/sonarqube/lib/sonar-application-*.jar | head -n 1").trim();
        Path tmpJar = createWorkTempFile("sq-dash-", ".jar");
        List<UiSourceRow> rows = new ArrayList<>();
        try {
            dockerCp(appJar, tmpJar);
            try (JarFile jf = new JarFile(tmpJar.toFile())) {
                var entries = jf.entries();
                while (entries.hasMoreElements()) {
                    JarEntry je = entries.nextElement();
                    String name = je.getName();
                    if (!name.startsWith("dashboards/builtins/") || !name.endsWith(".json") || name.endsWith("manifest.json")) {
                        continue;
                    }
                    try (InputStream is = jf.getInputStream(je)) {
                        JsonNode d = objectMapper.readTree(is.readAllBytes());
                        String dkey = d.path("key").asString("");
                        if (dkey.isEmpty()) {
                            continue;
                        }
                        if (!d.path("name").asString("").isEmpty()) {
                            rows.add(new UiSourceRow("dashboard." + dkey + ".name", "DASHBOARD", dkey, d.get("name").asString()));
                        }
                        if (!d.path("description").asString("").isEmpty()) {
                            rows.add(new UiSourceRow("dashboard." + dkey + ".description", "DASHBOARD", dkey, d.get("description").asString()));
                        }
                        if (d.path("layout").isString()) {
                            JsonNode layout = objectMapper.readTree(d.get("layout").asString());
                            for (JsonNode ch : layout.path("children")) {
                                String ck = ch.path("key").asString("");
                                if (!ck.isEmpty() && !ch.path("name").asString("").isEmpty()) {
                                    rows.add(new UiSourceRow("dashboard." + dkey + ".section." + ck + ".name", "DASHBOARD", dkey, ch.get("name").asString()));
                                }
                                if (!ck.isEmpty() && !ch.path("description").asString("").isEmpty()) {
                                    rows.add(new UiSourceRow("dashboard." + dkey + ".section." + ck + ".description", "DASHBOARD", dkey, ch.get("description").asString()));
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            Files.deleteIfExists(tmpJar);
        }
        upsertUiRows(rows, "DASHBOARD", version, Map.of());
    }

    private void upsertUiRows(List<UiSourceRow> rows, String scope, String version, Map<String, String> seedKo) {
        if (rows.isEmpty()) {
            return;
        }
        Set<String> types = new HashSet<>();
        for (UiSourceRow r : rows) {
            types.add(r.sourceType());
        }
        Map<String, String[]> existing = new HashMap<>();
        jdbc.sql("SELECT msg_key, src_sha256, status FROM ui_l10n_ko WHERE source_type IN (:types)")
                .param("types", types)
                .query((rs, _i) -> {
                    existing.put(rs.getString("msg_key"), new String[]{rs.getString("src_sha256"), rs.getString("status")});
                    return null;
                })
                .list();

        int inserted = 0, updated = 0, unchanged = 0, deprecated = 0;
        Set<String> seen = new HashSet<>();

        for (UiSourceRow r : rows) {
            seen.add(r.msgKey());
            String hash = HashUtils.sha256(r.srcText());
            String[] cur = existing.get(r.msgKey());
            if (cur == null) {
                String ko = seedKo.get(r.msgKey());
                boolean translated = ko != null && HANGUL.matcher(ko).find();
                jdbc.sql("""
                        INSERT INTO ui_l10n_ko (msg_key, source_type, category, src_sha256, src_text, ko_text, status, sonar_version)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                        .params(r.msgKey(), r.sourceType(), r.category(), hash, r.srcText(),
                                translated ? ko : null, translated ? "TRANSLATED" : "PENDING", version)
                        .update();
                inserted++;
            } else if (!cur[0].equals(hash)) {
                jdbc.sql("""
                        UPDATE ui_l10n_ko
                           SET source_type = ?, category = ?, src_sha256 = ?, src_text = ?,
                               status = 'NEEDS_UPDATE', sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                         WHERE msg_key = ?
                        """)
                        .params(r.sourceType(), r.category(), hash, r.srcText(), version, r.msgKey())
                        .update();
                updated++;
            } else if ("DEPRECATED".equals(cur[1])) {
                jdbc.sql("""
                        UPDATE ui_l10n_ko
                           SET status = CASE WHEN ko_text IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                               modi_dttm = CURRENT_TIMESTAMP
                         WHERE msg_key = ?
                        """)
                        .param(r.msgKey())
                        .update();
                unchanged++;
            } else {
                unchanged++;
            }
        }

        for (Map.Entry<String, String[]> e : existing.entrySet()) {
            if (!seen.contains(e.getKey()) && !"DEPRECATED".equals(e.getValue()[1])) {
                jdbc.sql("UPDATE ui_l10n_ko SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP WHERE msg_key = ?")
                        .param(e.getKey())
                        .update();
                deprecated++;
            }
        }

        jdbc.sql("""
                INSERT INTO l10n_sync_log (sonar_version, target_scope, inserted_cnt, updated_cnt, unchanged_cnt, deprecated_cnt)
                VALUES (?, ?, ?, ?, ?, ?)
                """)
                .params(version, scope, inserted, updated, unchanged, deprecated)
                .update();
        System.out.printf("[SYNC %s] inserted=%d updated=%d unchanged=%d deprecated=%d%n", scope, inserted, updated, unchanged, deprecated);
    }

    private void syncRules(String version) throws Exception {
        record RuleSrc(String ruleKey, String sectionKey, String contextKey, String language, String srcText) {
        }
        Map<String, String[]> rulesByUuid = new HashMap<>();
        Map<String, RuleSrc> sourceMap = new LinkedHashMap<>();

        try (var sConn = DriverManager.getConnection(props.getSonarDbUrl(), props.getSonarDbUsername(), props.getSonarDbPassword())) {
            try (PreparedStatement ps = sConn.prepareStatement("""
                    SELECT uuid,
                           COALESCE(plugin_name, '') || ':' || plugin_rule_key AS rule_key,
                           COALESCE(language, '') AS language,
                           COALESCE(name, '') AS name
                      FROM rules
                     WHERE COALESCE(status, '') <> 'REMOVED'
                       AND plugin_rule_key IS NOT NULL
                    """);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String uuid = rs.getString("uuid");
                    String rkey = rs.getString("rule_key");
                    String lang = rs.getString("language");
                    String name = rs.getString("name");
                    rulesByUuid.put(uuid, new String[]{rkey, lang});
                    if (!name.isBlank()) {
                        sourceMap.put(rkey + "\0__name__\0", new RuleSrc(rkey, "__name__", "", lang, name));
                    }
                }
            }
            try (PreparedStatement ps = sConn.prepareStatement("""
                    SELECT rule_uuid, kee, COALESCE(context_key, '') AS context_key, content
                      FROM rule_desc_sections
                    """);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String[] meta = rulesByUuid.get(rs.getString("rule_uuid"));
                    if (meta == null) {
                        continue;
                    }
                    String kee = rs.getString("kee");
                    String ctx = rs.getString("context_key");
                    String content = rs.getString("content");
                    if (content != null && !content.isBlank()) {
                        sourceMap.put(meta[0] + "\0" + kee + "\0" + ctx, new RuleSrc(meta[0], kee, ctx, meta[1], content));
                    }
                }
            }
        }

        Map<String, String[]> existing = new HashMap<>();
        jdbc.sql("SELECT rule_key, section_key, context_key, src_sha256, status FROM rule_l10n_ko")
                .query((rs, _i) -> {
                    String pk = rs.getString("rule_key") + "\0" + rs.getString("section_key") + "\0" + rs.getString("context_key");
                    existing.put(pk, new String[]{rs.getString("src_sha256"), rs.getString("status")});
                    return null;
                })
                .list();

        int inserted = 0, updated = 0, unchanged = 0, deprecated = 0;
        for (Map.Entry<String, RuleSrc> e : sourceMap.entrySet()) {
            RuleSrc src = e.getValue();
            String h = HashUtils.sha256(src.srcText());
            String[] cur = existing.get(e.getKey());
            if (cur == null) {
                jdbc.sql("""
                        INSERT INTO rule_l10n_ko (rule_key, section_key, context_key, language, src_sha256, src_text, status, sonar_version)
                        VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)
                        """)
                        .params(src.ruleKey(), src.sectionKey(), src.contextKey(), src.language(), h, src.srcText(), version)
                        .update();
                inserted++;
            } else if (!cur[0].equals(h)) {
                jdbc.sql("""
                        UPDATE rule_l10n_ko
                           SET language = ?, src_sha256 = ?, src_text = ?, status = 'NEEDS_UPDATE',
                               sonar_version = ?, modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND section_key = ? AND context_key = ?
                        """)
                        .params(src.language(), h, src.srcText(), version, src.ruleKey(), src.sectionKey(), src.contextKey())
                        .update();
                updated++;
            } else if ("DEPRECATED".equals(cur[1])) {
                jdbc.sql("""
                        UPDATE rule_l10n_ko
                           SET status = CASE WHEN ko_text IS NOT NULL THEN 'TRANSLATED' ELSE 'PENDING' END,
                               modi_dttm = CURRENT_TIMESTAMP
                         WHERE rule_key = ? AND section_key = ? AND context_key = ?
                        """)
                        .params(src.ruleKey(), src.sectionKey(), src.contextKey())
                        .update();
                unchanged++;
            } else {
                unchanged++;
            }
        }

        for (Map.Entry<String, String[]> e : existing.entrySet()) {
            if (!sourceMap.containsKey(e.getKey()) && !"DEPRECATED".equals(e.getValue()[1])) {
                String[] parts = e.getKey().split("\0", -1);
                jdbc.sql("UPDATE rule_l10n_ko SET status = 'DEPRECATED', modi_dttm = CURRENT_TIMESTAMP WHERE rule_key = ? AND section_key = ? AND context_key = ?")
                        .params(parts[0], parts[1], parts[2])
                        .update();
                deprecated++;
            }
        }

        jdbc.sql("""
                INSERT INTO l10n_sync_log (sonar_version, target_scope, inserted_cnt, updated_cnt, unchanged_cnt, deprecated_cnt)
                VALUES (?, 'RULES', ?, ?, ?, ?)
                """)
                .params(version, inserted, updated, unchanged, deprecated)
                .update();
        System.out.printf("[SYNC RULES] inserted=%d updated=%d unchanged=%d deprecated=%d%n", inserted, updated, unchanged, deprecated);
    }

    private Path createWorkTempFile(String prefix, String suffix) throws IOException {
        Path workDir = Path.of(props.getWorkDir());
        Files.createDirectories(workDir);
        return Files.createTempFile(workDir, prefix, suffix);
    }

    private String resolveDockerBin() {
        Path p = Path.of(props.getDockerBin());
        if (!p.isAbsolute()) {
            throw new IllegalArgumentException("docker-bin must be an absolute path: " + p);
        }
        return p.normalize().toString();
    }

    private String dockerExec(String shellCmd) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(resolveDockerBin(), "exec", props.getSonarContainer(), "sh", "-c", shellCmd)
                .redirectErrorStream(true)
                .start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException("docker exec failed: " + out);
        }
        return out;
    }

    private void dockerCp(String containerPath, Path dest) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(resolveDockerBin(), "cp", props.getSonarContainer() + ":" + containerPath, dest.toString())
                .redirectErrorStream(true)
                .start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException("docker cp failed: " + out);
        }
    }
}
