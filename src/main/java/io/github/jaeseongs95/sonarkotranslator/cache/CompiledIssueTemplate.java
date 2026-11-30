package io.github.jaeseongs95.sonarkotranslator.cache;

import java.util.regex.Pattern;

public record CompiledIssueTemplate(String ruleKey, Pattern pattern, String koTemplate, int priority) {
}
