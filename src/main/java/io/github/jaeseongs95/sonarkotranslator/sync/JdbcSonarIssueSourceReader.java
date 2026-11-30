package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class JdbcSonarIssueSourceReader implements SonarIssueSourceReader {

    private final L10nAppProperties props;

    public JdbcSonarIssueSourceReader(L10nAppProperties props) {
        this.props = props;
    }

    @Override
    public Map<String, IssueSourceRow> readDistinctIssueMessages() throws Exception {
        Map<String, IssueSourceRow> sourceMap = new LinkedHashMap<>();
        try (var sConn = DriverManager.getConnection(props.getSonarDbUrl(), props.getSonarDbUsername(), props.getSonarDbPassword());
             PreparedStatement ps = sConn.prepareStatement("""
                     SELECT DISTINCT COALESCE(r.plugin_name, '') || ':' || r.plugin_rule_key AS rule_key,
                            i.message
                       FROM issues i
                       JOIN rules r ON r.uuid = i.rule_uuid
                      WHERE i.message IS NOT NULL
                        AND r.plugin_rule_key IS NOT NULL
                     """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String rk = rs.getString("rule_key");
                String msg = rs.getString("message");
                if (!rk.isBlank() && msg != null && !msg.isBlank()) {
                    sourceMap.put(rk + "\0" + HashUtils.sha256(msg), new IssueSourceRow(rk, msg));
                }
            }
        }
        return sourceMap;
    }
}
