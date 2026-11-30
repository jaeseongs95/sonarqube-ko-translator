package io.github.jaeseongs95.sonarkotranslator.sync;

public record RuleSourceRow(String ruleKey, String sectionKey, String contextKey, String language, String srcText) {
}
