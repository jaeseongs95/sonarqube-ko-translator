package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class JdbcSonarRuleSourceReader implements SonarRuleSourceReader {

    private final L10nAppProperties props;

    public JdbcSonarRuleSourceReader(L10nAppProperties props) {
        this.props = props;
    }

    @Override
    public Map<String, RuleSourceRow> readActiveRulesAndSections() throws Exception {
        Map<String, String[]> rulesByUuid = new HashMap<>();
        Map<String, RuleSourceRow> sourceMap = new LinkedHashMap<>();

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
                        sourceMap.put(rkey + "\0__name__\0", new RuleSourceRow(rkey, "__name__", "", lang, name));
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
                        sourceMap.put(meta[0] + "\0" + kee + "\0" + ctx, new RuleSourceRow(meta[0], kee, ctx, meta[1], content));
                    }
                }
            }
        }
        return sourceMap;
    }
}
