package io.github.jaeseongs95.sonarkotranslator.seed;

import java.nio.file.Path;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Imports UI, setting, and dashboard Korean translations into {@code ui_l10n_ko} using ANSI SQL.
 */
@Service
public class UiTranslationImportService {

    private final JdbcClient jdbc;
    private final ObjectMapper objectMapper;

    public UiTranslationImportService(JdbcClient jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Transactional(rollbackFor = Exception.class)
    public int importUi(Path inputJson) throws Exception {
        JsonNode root = JsonFileSupport.readJsonAny(objectMapper, inputJson);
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
        return count;
    }
}
