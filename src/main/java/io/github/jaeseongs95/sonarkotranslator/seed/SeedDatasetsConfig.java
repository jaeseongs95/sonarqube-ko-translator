package io.github.jaeseongs95.sonarkotranslator.seed;

import io.github.jaeseongs95.sonarkotranslator.sync.IssueTemplateCompiler;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Configuration
public class SeedDatasetsConfig {

    private static final Logger log = LoggerFactory.getLogger(SeedDatasetsConfig.class);
    private static final String TS_TZ = "TIMESTAMP WITH TIME ZONE";

    private static final List<String> UI_COLUMNS = List.of(
            "msg_key", "source_type", "category", "src_sha256",
            "src_text", "ko_text", "status", "sonar_version", "rgsn_dttm", "modi_dttm"
    );

    private static final List<String> RULE_COLUMNS = List.of(
            "rule_key", "section_key", "context_key", "language", "src_sha256",
            "src_text", "ko_text", "status", "sonar_version", "rgsn_dttm", "modi_dttm"
    );

    private static final List<String> ISSUE_TPL_STR_COLUMNS = List.of(
            "rule_key", "template_sha256", "src_template", "match_regex",
            "ko_template", "status", "sonar_version", "rgsn_dttm", "modi_dttm"
    );

    private static final List<String> ISSUE_TPL_ALL_COLUMNS = List.of(
            "rule_key", "template_sha256", "src_template", "match_regex",
            "ko_template", "priority", "status", "sonar_version", "rgsn_dttm", "modi_dttm"
    );

    private static final Map<String, String> AUDIT_CAST_TYPES = Map.of(
            "rgsn_dttm", TS_TZ,
            "modi_dttm", TS_TZ
    );

    private static final Map<String, String> ISSUE_TPL_CAST_TYPES = Map.of(
            "priority", "INTEGER",
            "rgsn_dttm", TS_TZ,
            "modi_dttm", TS_TZ
    );

    @Bean
    public SeedDataset uiSeedDataset(JdbcClient jdbc, ObjectMapper objectMapper) {
        String selectSql = buildSelectExportSql("ui_l10n_ko", UI_COLUMNS, "ko_text", "source_type, msg_key");
        String mergeSql = buildAnsiMergeSql("ui_l10n_ko", List.of("msg_key"), UI_COLUMNS, AUDIT_CAST_TYPES);
        return new JdbcSeedDataset(
                "ui",
                "ui_l10n_ko.jsonl.gz",
                10,
                objectMapper,
                () -> jdbc.sql(selectSql)
                        .query((rs, _i) -> JsonFileSupport.rowToObjectNode(objectMapper, rs, UI_COLUMNS))
                        .list(),
                d -> {
                    jdbc.sql(mergeSql)
                            .params(JsonFileSupport.extractStringFields(d, UI_COLUMNS))
                            .update();
                    return true;
                }
        );
    }

    @Bean
    public SeedDataset ruleSeedDataset(JdbcClient jdbc, ObjectMapper objectMapper) {
        String selectSql = buildSelectExportSql(
                "rule_l10n_ko", RULE_COLUMNS, "ko_text", "language, rule_key, section_key, context_key");
        String mergeSql = buildAnsiMergeSql(
                "rule_l10n_ko", List.of("rule_key", "section_key", "context_key"), RULE_COLUMNS, AUDIT_CAST_TYPES);
        return new JdbcSeedDataset(
                "rules",
                "rule_l10n_ko.jsonl.gz",
                20,
                objectMapper,
                () -> jdbc.sql(selectSql)
                        .query((rs, _i) -> JsonFileSupport.rowToObjectNode(objectMapper, rs, RULE_COLUMNS))
                        .list(),
                d -> {
                    jdbc.sql(mergeSql)
                            .params(JsonFileSupport.extractStringFields(d, RULE_COLUMNS))
                            .update();
                    return true;
                }
        );
    }

    @Bean
    public SeedDataset issueTemplateSeedDataset(JdbcClient jdbc, ObjectMapper objectMapper) {
        String selectSql = buildSelectExportSql(
                "issue_msg_template_ko", ISSUE_TPL_ALL_COLUMNS, "ko_template",
                "priority ASC, rule_key, template_sha256");
        String mergeSql = buildAnsiMergeSql(
                "issue_msg_template_ko", List.of("rule_key", "template_sha256"),
                ISSUE_TPL_ALL_COLUMNS, ISSUE_TPL_CAST_TYPES);
        return new JdbcSeedDataset(
                "issueTemplates",
                "issue_msg_template_ko.jsonl.gz",
                30,
                objectMapper,
                () -> jdbc.sql(selectSql)
                        .query((rs, _i) -> {
                            String matchRegex = rs.getString("match_regex");
                            if (!IssueTemplateCompiler.isLinearSafeRegex(matchRegex)) {
                                log.warn("Skipping unsafe non-linear issue template regex during seed export for {}",
                                        rs.getString("rule_key"));
                                return null;
                            }
                            ObjectNode node = JsonFileSupport.rowToObjectNode(objectMapper, rs, ISSUE_TPL_STR_COLUMNS);
                            node.put("priority", rs.getInt("priority"));
                            return node;
                        })
                        .list()
                        .stream()
                        .filter(Objects::nonNull)
                        .toList(),
                d -> {
                    String matchRegex = d.path("match_regex").asString(null);
                    if (!IssueTemplateCompiler.isLinearSafeRegex(matchRegex)) {
                        log.warn("Skipping unsafe non-linear issue template regex during seed import for {}",
                                d.path("rule_key").asString("<unknown>"));
                        return false;
                    }
                    jdbc.sql(mergeSql)
                            .params(
                                    d.get("rule_key").asString(), d.get("template_sha256").asString(),
                                    d.get("src_template").asString(), matchRegex,
                                    d.get("ko_template").asString(), d.path("priority").asInt(100),
                                    d.get("status").asString(), d.get("sonar_version").asString(),
                                    d.get("rgsn_dttm").asString(), d.get("modi_dttm").asString()
                            )
                            .update();
                    return true;
                },
                () -> pruneUnsafeIssueTemplates(jdbc)
        );
    }

    private static void pruneUnsafeIssueTemplates(JdbcClient jdbc) {
        record TemplateKey(String ruleKey, String templateSha256) {
        }
        List<TemplateKey> unsafeKeys = jdbc.sql("""
                SELECT rule_key, template_sha256, match_regex
                  FROM issue_msg_template_ko
                """)
                .query((rs, _i) -> IssueTemplateCompiler.isLinearSafeRegex(rs.getString("match_regex"))
                        ? null
                        : new TemplateKey(rs.getString("rule_key"), rs.getString("template_sha256")))
                .list()
                .stream()
                .filter(Objects::nonNull)
                .toList();
        for (TemplateKey key : unsafeKeys) {
            jdbc.sql("DELETE FROM issue_msg_template_ko WHERE rule_key = ? AND template_sha256 = ?")
                    .params(key.ruleKey(), key.templateSha256())
                    .update();
        }
        if (!unsafeKeys.isEmpty()) {
            log.info("Pruned {} legacy unsafe issue template row(s) from issue_msg_template_ko", unsafeKeys.size());
        }
    }

    private static String buildSelectExportSql(String table, List<String> allCols, String nonNullCol, String orderBy) {
        String projection = allCols.stream()
                .map(c -> ("rgsn_dttm".equals(c) || "modi_dttm".equals(c))
                        ? "CAST(" + c + " AS CHARACTER VARYING) AS " + c
                        : c)
                .collect(Collectors.joining(", "));
        return "SELECT " + projection
                + " FROM " + table
                + " WHERE status = 'TRANSLATED' AND " + nonNullCol + " IS NOT NULL"
                + " ORDER BY " + orderBy;
    }

    private static String buildAnsiMergeSql(
            String table,
            List<String> keyCols,
            List<String> allCols,
            Map<String, String> castTypes
    ) {
        String sourceSelect = allCols.stream()
                .map(c -> "CAST(? AS " + castTypes.getOrDefault(c, "CHARACTER VARYING") + ") AS " + c)
                .collect(Collectors.joining(", "));
        String joinCondition = keyCols.stream()
                .map(k -> "t." + k + " = s." + k)
                .collect(Collectors.joining(" AND "));
        String updateSet = allCols.stream()
                .filter(c -> !keyCols.contains(c) && !"rgsn_dttm".equals(c))
                .map(c -> c + " = s." + c)
                .collect(Collectors.joining(", "));
        String insertCols = String.join(", ", allCols);
        String insertVals = allCols.stream()
                .map(c -> "s." + c)
                .collect(Collectors.joining(", "));
        return "MERGE INTO " + table + " AS t"
                + " USING (SELECT " + sourceSelect + ") AS s"
                + " ON (" + joinCondition + ")"
                + " WHEN MATCHED THEN UPDATE SET " + updateSet
                + " WHEN NOT MATCHED THEN INSERT (" + insertCols + ") VALUES (" + insertVals + ")";
    }
}
