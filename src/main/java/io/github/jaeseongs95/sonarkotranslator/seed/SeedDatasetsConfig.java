package io.github.jaeseongs95.sonarkotranslator.seed;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

@Configuration
public class SeedDatasetsConfig {

    private static final List<String> UI_COLUMNS = List.of(
            "msg_key", "source_type", "category", "src_sha256",
            "src_text", "ko_text", "status", "sonar_version", "rgsn_dttm", "modi_dttm"
    );

    private static final List<String> RULE_COLUMNS = List.of(
            "rule_key", "section_key", "context_key", "language", "src_sha256",
            "src_text", "ko_text", "status", "sonar_version", "rgsn_dttm", "modi_dttm"
    );

    @Bean
    public SeedDataset uiSeedDataset(JdbcClient jdbc, ObjectMapper objectMapper) {
        return new JdbcSeedDataset(
                "ui",
                "ui_l10n_ko.jsonl.gz",
                10,
                objectMapper,
                () -> jdbc.sql("""
                        SELECT msg_key, source_type, category, src_sha256, src_text, ko_text, status, sonar_version,
                               CAST(rgsn_dttm AS CHARACTER VARYING) AS rgsn_dttm,
                               CAST(modi_dttm AS CHARACTER VARYING) AS modi_dttm
                          FROM ui_l10n_ko
                         WHERE status = 'TRANSLATED' AND ko_text IS NOT NULL
                         ORDER BY source_type, msg_key
                        """)
                        .query((rs, _i) -> JsonFileSupport.rowToObjectNode(objectMapper, rs, UI_COLUMNS))
                        .list(),
                d -> jdbc.sql("""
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
                        .params(JsonFileSupport.extractStringFields(d, UI_COLUMNS))
                        .update()
        );
    }

    @Bean
    public SeedDataset ruleSeedDataset(JdbcClient jdbc, ObjectMapper objectMapper) {
        return new JdbcSeedDataset(
                "rules",
                "rule_l10n_ko.jsonl.gz",
                20,
                objectMapper,
                () -> jdbc.sql("""
                        SELECT rule_key, section_key, context_key, language, src_sha256, src_text, ko_text, status, sonar_version,
                               CAST(rgsn_dttm AS CHARACTER VARYING) AS rgsn_dttm,
                               CAST(modi_dttm AS CHARACTER VARYING) AS modi_dttm
                          FROM rule_l10n_ko
                         WHERE status = 'TRANSLATED' AND ko_text IS NOT NULL
                         ORDER BY language, rule_key, section_key, context_key
                        """)
                        .query((rs, _i) -> JsonFileSupport.rowToObjectNode(objectMapper, rs, RULE_COLUMNS))
                        .list(),
                d -> jdbc.sql("""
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
                        .params(JsonFileSupport.extractStringFields(d, RULE_COLUMNS))
                        .update()
        );
    }
}
