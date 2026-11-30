package io.github.jaeseongs95.sonarkotranslator.sync;

import java.util.Map;

public interface SonarRuleSourceReader {

    Map<String, RuleSourceRow> readActiveRulesAndSections() throws Exception;
}
