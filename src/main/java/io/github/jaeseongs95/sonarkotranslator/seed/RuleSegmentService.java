package io.github.jaeseongs95.sonarkotranslator.seed;

import io.github.jaeseongs95.sonarkotranslator.dom.HtmlRuleDomService;
import io.github.jaeseongs95.sonarkotranslator.dom.SegmentItem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Extracts untranslated rule DOM segments and reconstructs localized rule HTML in {@code rule_l10n_ko}.
 */
@Service
public class RuleSegmentService {

    private record PendingRow(String hash, String sectionKey, String language, String srcText) {
    }

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final HtmlRuleDomService domService;

    public RuleSegmentService(
            JdbcClient jdbc,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            HtmlRuleDomService domService
    ) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.domService = domService;
    }

    public void extractRules(Path outJsonlGz) throws Exception {
        Files.createDirectories(outJsonlGz.toAbsolutePath().getParent());
        Map<String, SegmentItem> uniqueSegments = new LinkedHashMap<>();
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

        int titles = 0;
        int bodies = 0;
        int comments = 0;
        List<ObjectNode> jsonRows = new ArrayList<>(uniqueSegments.size());
        for (SegmentItem s : uniqueSegments.values()) {
            switch (s.kind()) {
                case "title" -> titles++;
                case "body" -> bodies++;
                case "comment" -> comments++;
                default -> {
                    // Other segment kinds are serialized without separate counter increments
                }
            }
            ObjectNode obj = objectMapper.createObjectNode();
            obj.put("id", s.id());
            obj.put("k", s.kind());
            obj.put("t", s.text());
            jsonRows.add(obj);
        }
        JsonFileSupport.writeJsonlGz(objectMapper, outJsonlGz, jsonRows);
        System.out.printf("EXTRACTED_SEGMENTS total=%d title=%d body=%d comment=%d uniqueHashes=%d fileSize=%d%n",
                uniqueSegments.size(), titles, bodies, comments, byHash.size(), Files.size(outJsonlGz));
    }

    @Transactional(rollbackFor = Exception.class)
    public void reconstructRules(Path translatedJsonGz) throws Exception {
        JsonNode root = JsonFileSupport.readJsonAny(objectMapper, translatedJsonGz);
        Map<String, String> koById = new HashMap<>();
        for (var e : root.properties()) {
            String v = e.getValue().asString("");
            if (!v.isBlank()) {
                koById.put(e.getKey(), v);
            }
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
}
