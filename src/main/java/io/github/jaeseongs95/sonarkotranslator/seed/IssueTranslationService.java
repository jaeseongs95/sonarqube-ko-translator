package io.github.jaeseongs95.sonarkotranslator.seed;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Extracts untranslated issue messages and templates into gzip JSONL and imports translations via batch ANSI SQL.
 */
@Service
public class IssueTranslationService {

    private static final int BATCH_SIZE = 1000;
    private static final String ISSUE_PREFIX = "issue:";
    private static final String TPL_PREFIX = "tpl:";

    private final JdbcClient jdbc;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public IssueTranslationService(JdbcClient jdbc, JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public int extractIssues(Path outJsonlGz) throws Exception {
        Files.createDirectories(outJsonlGz.toAbsolutePath().getParent());
        List<ObjectNode> rows = new ArrayList<>();

        jdbc.sql("""
                SELECT rule_key, src_sha256, src_text
                  FROM issue_msg_ko
                 WHERE status IN ('PENDING', 'NEEDS_UPDATE')
                 ORDER BY rule_key, src_sha256
                """)
                .query((rs, _i) -> {
                    ObjectNode o = objectMapper.createObjectNode();
                    String rk = rs.getString("rule_key");
                    String sha = rs.getString("src_sha256");
                    o.put("id", ISSUE_PREFIX + rk + "|" + sha);
                    o.put("k", "issue");
                    o.put("r", rk);
                    o.put("t", rs.getString("src_text"));
                    rows.add(o);
                    return null;
                })
                .list();

        int exactCount = rows.size();
        jdbc.sql("""
                SELECT rule_key, template_sha256, src_template
                  FROM issue_msg_template_ko
                 WHERE status IN ('PENDING', 'NEEDS_UPDATE')
                 ORDER BY priority ASC, rule_key, template_sha256
                """)
                .query((rs, _i) -> {
                    ObjectNode o = objectMapper.createObjectNode();
                    String rk = rs.getString("rule_key");
                    String sha = rs.getString("template_sha256");
                    o.put("id", TPL_PREFIX + rk + "|" + sha);
                    o.put("k", "template");
                    o.put("r", rk);
                    o.put("t", rs.getString("src_template"));
                    rows.add(o);
                    return null;
                })
                .list();

        int tplCount = rows.size() - exactCount;
        JsonFileSupport.writeJsonlGz(objectMapper, outJsonlGz, rows);
        System.out.printf("EXTRACTED_ISSUES total=%d exact=%d templates=%d fileSize=%d%n",
                rows.size(), exactCount, tplCount, Files.size(outJsonlGz));
        return rows.size();
    }

    @Transactional(rollbackFor = Exception.class)
    public int importIssues(Path translatedJsonGz) throws Exception {
        JsonNode root = JsonFileSupport.readJsonAny(objectMapper, translatedJsonGz);
        List<Object[]> exactParams = new ArrayList<>();
        List<Object[]> tplParams = new ArrayList<>();

        for (var entry : root.properties()) {
            String ko = entry.getValue().asString("");
            if (ko.isBlank()) {
                continue;
            }
            String key = entry.getKey();
            if (key.startsWith(ISSUE_PREFIX)) {
                addSplitKeyParams(exactParams, key.substring(ISSUE_PREFIX.length()), ko.strip());
            } else if (key.startsWith(TPL_PREFIX)) {
                addSplitKeyParams(tplParams, key.substring(TPL_PREFIX.length()), ko.strip());
            }
        }

        int exactUpdated = flushBatches("""
                UPDATE issue_msg_ko
                   SET ko_text = ?, status = 'TRANSLATED', modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND src_sha256 = ?
                """, exactParams);
        int tplUpdated = flushBatches("""
                UPDATE issue_msg_template_ko
                   SET ko_template = ?, status = 'TRANSLATED', modi_dttm = CURRENT_TIMESTAMP
                 WHERE rule_key = ? AND template_sha256 = ?
                """, tplParams);

        System.out.printf("IMPORTED_ISSUES exact=%d templates=%d%n", exactUpdated, tplUpdated);
        return exactUpdated + tplUpdated;
    }

    private static void addSplitKeyParams(List<Object[]> out, String composite, String ko) {
        int sep = composite.lastIndexOf('|');
        if (sep > 0 && sep + 1 < composite.length()) {
            out.add(new Object[]{ko, composite.substring(0, sep), composite.substring(sep + 1)});
        }
    }

    private int flushBatches(String sql, List<Object[]> params) {
        int total = 0;
        for (int i = 0; i < params.size(); i += BATCH_SIZE) {
            List<Object[]> chunk = params.subList(i, Math.min(i + BATCH_SIZE, params.size()));
            jdbcTemplate.batchUpdate(sql, chunk);
            total += chunk.size();
        }
        return total;
    }
}
