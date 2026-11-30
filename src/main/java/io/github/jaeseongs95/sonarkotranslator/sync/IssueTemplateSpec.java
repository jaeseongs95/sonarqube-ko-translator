package io.github.jaeseongs95.sonarkotranslator.sync;

public record IssueTemplateSpec(String ruleKey, String srcTemplate, String matchRegex, int priority) {
}
