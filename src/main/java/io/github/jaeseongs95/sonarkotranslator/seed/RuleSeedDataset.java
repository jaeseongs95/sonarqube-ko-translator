package io.github.jaeseongs95.sonarkotranslator.seed;

import java.nio.file.Path;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Component
public class RuleSeedDataset implements SeedDataset {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public RuleSeedDataset(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "rules";
    }

    @Override
    public String fileName() {
        return "rule_l10n_ko.jsonl.gz";
    }

    @Override
    public int order() {
        return 20;
    }

    @Override
    public int exportTo(Path file) throws Exception {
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
        return JsonFileSupport.writeJsonlGz(objectMapper, file, rows);
    }

    @Override
    public int importFrom(Path file) throws Exception {
        return JsonFileSupport.forEachJsonlGz(objectMapper, file, d -> jdbc.sql("""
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
                .update());
    }
}
