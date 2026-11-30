package io.github.jaeseongs95.sonarkotranslator.service;

import io.github.jaeseongs95.sonarkotranslator.service.HtmlRuleDomService.SegmentItem;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Handles UI translation imports, rule DOM segment extraction/reconstruction, and portable gzip JSONL seed export/import.
 * All queries strictly adhere to ANSI SQL.
 */
@Service
public class SeedService {

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final HtmlRuleDomService domService;

    public SeedService(JdbcClient jdbc, JdbcTemplate jdbcTemplate, ObjectMapper objectMapper, HtmlRuleDomService domService) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.domService = domService;
    }

    @Transactional(rollbackFor = Exception.class)
    public void importUi(Path inputJson) throws Exception {
        JsonNode root = readJsonAny(inputJson);
        int count = 0;
        for (var entry : root.properties()) {
            String ko = entry.getValue().asString("");
            if (!ko.isBlank()) {
                jdbc.sql("""
                        UPDATE ui_l10n_ko
                           SET ko_text = ?, status = 'TRANSLATED', modi_dttm = CURRENT_TIMESTAMP
                         WHERE msg_key = ?
                        """)
                        .params(ko, entry.getKey())
                        .update();
                count++;
            }
        }
        System.out.println("IMPORTED_UI count=" + count);
    }

    public void extractRules(Path outJsonlGz) throws Exception {
        Files.createDirectories(outJsonlGz.toAbsolutePath().getParent());
        Map<String, SegmentItem> uniqueSegments = new LinkedHashMap<>();

        record PendingRow(String hash, String sectionKey, String language, String srcText) {
        }
        Map<String, PendingRow> byHash = new LinkedHashMap<>();

        jdbc.sql("""
                SELECT src_sha256, section_key, language, src_text
                  FROM rule_l10n_ko
                 WHERE status IN ('PENDING', 'NEEDS_UPDATE')
                 ORDER BY CASE language
                            WHEN 'java' THEN 1
                            WHEN 'js' THEN 2
                            WHEN 'ts' THEN 3
                            WHEN 'kotlin' THEN 4
                            WHEN 'php' THEN 5
                            WHEN 'py' THEN 6
                            WHEN 'css' THEN 7
                            WHEN 'web' THEN 8
                            WHEN 'docker' THEN 9
                            WHEN 'xml' THEN 10
                            WHEN 'secrets' THEN 11
                            ELSE 50
                          END, rule_key
                """)
                .query((rs, _i) -> {
                    String h = rs.getString("src_sha256");
                    byHash.putIfAbsent(h, new PendingRow(
                            h,
                            rs.getString("section_key"),
                            rs.getString("language"),
                            rs.getString("src_text")
                    ));
                    return null;
                })
                .list();

        for (PendingRow row : byHash.values()) {
            if ("__name__".equals(row.sectionKey())) {
                String id = HtmlRuleDomService.segmentId("title", row.srcText());
                uniqueSegments.putIfAbsent(id, new SegmentItem(id, "title", row.srcText()));
            } else {
                for (SegmentItem seg : domService.extractFromHtml(row.srcText(), row.language())) {
                    uniqueSegments.putIfAbsent(seg.id(), seg);
                }
            }
        }

        int titles = 0, bodies = 0, comments = 0;
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(outJsonlGz)), StandardCharsets.UTF_8))) {
            for (SegmentItem s : uniqueSegments.values()) {
                switch (s.kind()) {
                    case "title" -> titles++;
                    case "body" -> bodies++;
                    case "comment" -> comments++;
                }
                ObjectNode obj = objectMapper.createObjectNode();
                obj.put("id", s.id());
                obj.put("k", s.kind());
                obj.put("t", s.text());
                bw.write(objectMapper.writeValueAsString(obj));
                bw.newLine();
            }
        }
        System.out.printf("EXTRACTED_SEGMENTS total=%d title=%d body=%d comment=%d uniqueHashes=%d fileSize=%d%n",
                uniqueSegments.size(), titles, bodies, comments, byHash.size(), Files.size(outJsonlGz));
    }

    @Transactional(rollbackFor = Exception.class)
    public void reconstructRules(Path translatedJsonGz) throws Exception {
        JsonNode root = readJsonAny(translatedJsonGz);
        Map<String, String> koById = new HashMap<>();
        for (var e : root.properties()) {
            String v = e.getValue().asString("");
            if (!v.isBlank()) {
                koById.put(e.getKey(), v);
            }
        }

        record PendingRow(String hash, String sectionKey, String language, String srcText) {
        }
        Map<String, PendingRow> byHash = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT src_sha256, section_key, language, src_text
                  FROM rule_l10n_ko
                 WHERE status IN ('PENDING', 'NEEDS_UPDATE')
                """)
                .query((rs, _i) -> {
                    String h = rs.getString("src_sha256");
                    byHash.putIfAbsent(h, new PendingRow(
                            h,
                            rs.getString("section_key"),
                            rs.getString("language"),
                            rs.getString("src_text")
                    ));
                    return null;
                })
                .list();

        List<Object[]> batchParams = new ArrayList<>(Math.min(1000, byHash.size()));
        int updatedHashes = 0;
        String updateSql = """
                UPDATE rule_l10n_ko
                   SET ko_text = ?, status = 'TRANSLATED', modi_dttm = CURRENT_TIMESTAMP
                 WHERE src_sha256 = ?
                """;
        for (PendingRow row : byHash.values()) {
            String koResult;
            if ("__name__".equals(row.sectionKey())) {
                String segId = HtmlRuleDomService.segmentId("title", row.srcText());
                koResult = koById.getOrDefault(segId, row.srcText());
            } else {
                koResult = domService.reconstructHtml(row.srcText(), row.language(), koById);
            }
            batchParams.add(new Object[]{koResult, row.hash()});
            updatedHashes++;
            if (batchParams.size() >= 1000) {
                jdbcTemplate.batchUpdate(updateSql, batchParams);
                batchParams.clear();
            }
        }
        if (!batchParams.isEmpty()) {
            jdbcTemplate.batchUpdate(updateSql, batchParams);
            batchParams.clear();
        }

        List<String> statusSummary = jdbc.sql("SELECT status || '=' || COUNT(*) FROM rule_l10n_ko GROUP BY status ORDER BY status")
                .query(String.class)
                .list();
        System.out.println("RECONSTRUCTED hashes=" + updatedHashes + " status=" + statusSummary);
    }

    public void exportSeed(Path outDir) throws Exception {
        Files.createDirectories(outDir);
        Path uiPath = outDir.resolve("ui_l10n_ko.jsonl.gz");
        int uiCount = 0;
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(uiPath)), StandardCharsets.UTF_8))) {
            List<ObjectNode> rows = jdbc.sql("""
                    SELECT msg_key, source_type, category, src_sha256, src_text, ko_text, status, sonar_version,
                           CAST(rgsn_dttm AS CHARACTER VARYING) AS rgsn_dttm,
                           CAST(modi_dttm AS CHARACTER VARYING) AS modi_dttm
                      FROM ui_l10n_ko
                     WHERE status = 'TRANSLATED' AND ko_text IS NOT NULL
                     ORDER BY source_type, msg_key
                    """)
                    .query((rs, _i) -> {
                        ObjectNode o = objectMapper.createObjectNode();
                        o.put("msg_key", rs.getString("msg_key"));
                        o.put("source_type", rs.getString("source_type"));
                        o.put("category", rs.getString("category"));
                        o.put("src_sha256", rs.getString("src_sha256"));
                        o.put("src_text", rs.getString("src_text"));
                        o.put("ko_text", rs.getString("ko_text"));
                        o.put("status", rs.getString("status"));
                        o.put("sonar_version", rs.getString("sonar_version"));
                        o.put("rgsn_dttm", rs.getString("rgsn_dttm"));
                        o.put("modi_dttm", rs.getString("modi_dttm"));
                        return o;
                    })
                    .list();
            for (ObjectNode o : rows) {
                bw.write(objectMapper.writeValueAsString(o));
                bw.newLine();
                uiCount++;
            }
        }

        Path rulePath = outDir.resolve("rule_l10n_ko.jsonl.gz");
        int ruleCount = 0;
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(rulePath)), StandardCharsets.UTF_8))) {
            List<ObjectNode> rows = jdbc.sql("""
                    SELECT rule_key, section_key, context_key, language, src_sha256, src_text, ko_text, status, sonar_version,
                           CAST(rgsn_dttm AS CHARACTER VARYING) AS rgsn_dttm,
                           CAST(modi_dttm AS CHARACTER VARYING) AS modi_dttm
                      FROM rule_l10n_ko
                     WHERE status = 'TRANSLATED' AND ko_text IS NOT NULL
                     ORDER BY language, rule_key, section_key, context_key
                    """)
                    .query((rs, _i) -> {
                        ObjectNode o = objectMapper.createObjectNode();
                        o.put("rule_key", rs.getString("rule_key"));
                        o.put("section_key", rs.getString("section_key"));
                        o.put("context_key", rs.getString("context_key"));
                        o.put("language", rs.getString("language"));
                        o.put("src_sha256", rs.getString("src_sha256"));
                        o.put("src_text", rs.getString("src_text"));
                        o.put("ko_text", rs.getString("ko_text"));
                        o.put("status", rs.getString("status"));
                        o.put("sonar_version", rs.getString("sonar_version"));
                        o.put("rgsn_dttm", rs.getString("rgsn_dttm"));
                        o.put("modi_dttm", rs.getString("modi_dttm"));
                        return o;
                    })
                    .list();
            for (ObjectNode o : rows) {
                bw.write(objectMapper.writeValueAsString(o));
                bw.newLine();
                ruleCount++;
            }
        }
        System.out.printf("EXPORTED ui=%d (%dB) rules=%d (%dB)%n",
                uiCount, Files.size(uiPath), ruleCount, Files.size(rulePath));
    }

    @Transactional(rollbackFor = Exception.class)
    public void importSeed(Path seedDir) throws Exception {
        Path uiPath = seedDir.resolve("ui_l10n_ko.jsonl.gz");
        int uiCnt = 0;
        if (Files.exists(uiPath)) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    new GZIPInputStream(Files.newInputStream(uiPath)), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    JsonNode d = objectMapper.readTree(line);
                    jdbc.sql("""
                            MERGE INTO ui_l10n_ko AS t
                            USING (SELECT CAST(? AS CHARACTER VARYING) AS msg_key,
                                          CAST(? AS CHARACTER VARYING) AS source_type,
                                          CAST(? AS CHARACTER VARYING) AS category,
                                          CAST(? AS CHARACTER VARYING) AS src_sha256,
                                          CAST(? AS CHARACTER VARYING) AS src_text,
                                          CAST(? AS CHARACTER VARYING) AS ko_text,
                                          CAST(? AS CHARACTER VARYING) AS status,
                                          CAST(? AS CHARACTER VARYING) AS sonar_version,
                                          CAST(? AS TIMESTAMP WITH TIME ZONE) AS rgsn_dttm,
                                          CAST(? AS TIMESTAMP WITH TIME ZONE) AS modi_dttm) AS s
                               ON (t.msg_key = s.msg_key)
                             WHEN MATCHED THEN
                                  UPDATE SET source_type = s.source_type, category = s.category,
                                             src_sha256 = s.src_sha256, src_text = s.src_text,
                                             ko_text = s.ko_text, status = s.status,
                                             sonar_version = s.sonar_version, modi_dttm = s.modi_dttm
                             WHEN NOT MATCHED THEN
                                  INSERT (msg_key, source_type, category, src_sha256, src_text, ko_text, status, sonar_version, rgsn_dttm, modi_dttm)
                                  VALUES (s.msg_key, s.source_type, s.category, s.src_sha256, s.src_text, s.ko_text, s.status, s.sonar_version, s.rgsn_dttm, s.modi_dttm)
                            """)
                            .params(
                                    d.get("msg_key").asString(), d.get("source_type").asString(),
                                    d.get("category").asString(), d.get("src_sha256").asString(),
                                    d.get("src_text").asString(), d.get("ko_text").asString(),
                                    d.get("status").asString(), d.get("sonar_version").asString(),
                                    d.get("rgsn_dttm").asString(), d.get("modi_dttm").asString()
                            )
                            .update();
                    uiCnt++;
                }
            }
        }

        Path rulePath = seedDir.resolve("rule_l10n_ko.jsonl.gz");
        int ruleCnt = 0;
        if (Files.exists(rulePath)) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    new GZIPInputStream(Files.newInputStream(rulePath)), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    JsonNode d = objectMapper.readTree(line);
                    jdbc.sql("""
                            MERGE INTO rule_l10n_ko AS t
                            USING (SELECT CAST(? AS CHARACTER VARYING) AS rule_key,
                                          CAST(? AS CHARACTER VARYING) AS section_key,
                                          CAST(? AS CHARACTER VARYING) AS context_key,
                                          CAST(? AS CHARACTER VARYING) AS language,
                                          CAST(? AS CHARACTER VARYING) AS src_sha256,
                                          CAST(? AS CHARACTER VARYING) AS src_text,
                                          CAST(? AS CHARACTER VARYING) AS ko_text,
                                          CAST(? AS CHARACTER VARYING) AS status,
                                          CAST(? AS CHARACTER VARYING) AS sonar_version,
                                          CAST(? AS TIMESTAMP WITH TIME ZONE) AS rgsn_dttm,
                                          CAST(? AS TIMESTAMP WITH TIME ZONE) AS modi_dttm) AS s
                               ON (t.rule_key = s.rule_key AND t.section_key = s.section_key AND t.context_key = s.context_key)
                             WHEN MATCHED THEN
                                  UPDATE SET language = s.language, src_sha256 = s.src_sha256,
                                             src_text = s.src_text, ko_text = s.ko_text, status = s.status,
                                             sonar_version = s.sonar_version, modi_dttm = s.modi_dttm
                             WHEN NOT MATCHED THEN
                                  INSERT (rule_key, section_key, context_key, language, src_sha256, src_text, ko_text, status, sonar_version, rgsn_dttm, modi_dttm)
                                  VALUES (s.rule_key, s.section_key, s.context_key, s.language, s.src_sha256, s.src_text, s.ko_text, s.status, s.sonar_version, s.rgsn_dttm, s.modi_dttm)
                            """)
                            .params(
                                    d.get("rule_key").asString(), d.get("section_key").asString(),
                                    d.get("context_key").asString(), d.get("language").asString(),
                                    d.get("src_sha256").asString(), d.get("src_text").asString(),
                                    d.get("ko_text").asString(), d.get("status").asString(),
                                    d.get("sonar_version").asString(), d.get("rgsn_dttm").asString(),
                                    d.get("modi_dttm").asString()
                            )
                            .update();
                    ruleCnt++;
                }
            }
        }
        System.out.printf("IMPORTED_SEED ui=%d rules=%d%n", uiCnt, ruleCnt);
    }

    private JsonNode readJsonAny(Path path) throws Exception {
        if (path.getFileName().toString().endsWith(".gz")) {
            try (GZIPInputStream gis = new GZIPInputStream(Files.newInputStream(path))) {
                return objectMapper.readTree(gis.readAllBytes());
            }
        }
        return objectMapper.readTree(Files.readAllBytes(path));
    }
}
