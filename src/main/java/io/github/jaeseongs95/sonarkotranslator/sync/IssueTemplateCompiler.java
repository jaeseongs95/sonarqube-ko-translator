package io.github.jaeseongs95.sonarkotranslator.sync;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Normalizes analyzer issue message format strings into ordered placeholders ({@code {0}, {1}, ...})
 * and compiles linear, ReDoS-safe anchored regular expressions.
 */
@Component
public class IssueTemplateCompiler {

    private static final Pattern PLACEHOLDER = Pattern.compile("%(?:[1-9]\\d*\\$)?[sd]|\\{\\d++\\}|\\{\\{[A-Za-z0-9_.-]++\\}\\}");
    private static final Pattern WARNING_PLACEHOLDER = Pattern.compile("%(?:[1-9]\\d*\\$)?[sdf]|\\{\\d++\\}|\\{\\{[A-Za-z0-9_.-]++\\}\\}");

    public IssueTemplateSpec compile(String ruleKey, String rawTemplate) {
        String cleaned = rawTemplate.replace("%n", " ").replaceAll("\\s++", " ").trim();
        return compileNormalized(ruleKey, cleaned, PLACEHOLDER, "", "\\s++", 4);
    }

    public IssueTemplateSpec compileWarning(String ruleKey, String rawTemplate) {
        String cleaned = rawTemplate
                .replace("\r\n", "\n")
                .replace("%n", "\n")
                .replaceAll("[ \\t]++", " ")
                .trim();
        return compileNormalized(ruleKey, cleaned, WARNING_PLACEHOLDER, "(?s)", "\\n", 6);
    }

    private static IssueTemplateSpec compileNormalized(
            String ruleKey,
            String cleaned,
            Pattern placeholderPattern,
            String regexPrefix,
            String lineBreakRegex,
            int lengthDivisor
    ) {
        StringBuilder normalized = new StringBuilder(cleaned.length() + 8);
        StringBuilder regex = new StringBuilder(cleaned.length() + 32).append(regexPrefix).append('^');

        Matcher m = placeholderPattern.matcher(cleaned);
        int last = 0;
        int argIdx = 0;
        while (m.find()) {
            if (m.start() > last) {
                String lit = cleaned.substring(last, m.start());
                normalized.append(lit);
                appendLiteralRegex(regex, lit, lineBreakRegex);
            }
            char prev = m.start() > 0 ? cleaned.charAt(m.start() - 1) : '\0';
            char next = m.end() < cleaned.length() ? cleaned.charAt(m.end()) : '\0';
            regex.append(captureGroupFor(m.group(), prev, next));
            normalized.append('{').append(argIdx++).append('}');
            last = m.end();
        }
        if (last < cleaned.length()) {
            String lit = cleaned.substring(last);
            normalized.append(lit);
            appendLiteralRegex(regex, lit, lineBreakRegex);
        }
        regex.append('$');

        String normStr = normalized.toString();
        int priority = Math.max(10, 100 - Math.min(50, normStr.length() / lengthDivisor) + argIdx * 5);
        return new IssueTemplateSpec(ruleKey, normStr, regex.toString(), priority);
    }

    private static void appendLiteralRegex(StringBuilder regex, String lit, String lineBreakRegex) {
        if (!"\\n".equals(lineBreakRegex)) {
            regex.append(Pattern.quote(lit));
            return;
        }
        String[] parts = lit.split("\n", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                regex.append("\\R");
            }
            if (!parts[i].isEmpty()) {
                regex.append(Pattern.quote(parts[i]));
            }
        }
    }

    private static String captureGroupFor(String token, char prev, char next) {
        if (token.startsWith("%") && token.endsWith("d")) {
            return "(\\d++)";
        }
        if (prev == '"' && next == '"') {
            return "([^\"]++)";
        }
        if (prev == '\'' && next == '\'') {
            return "([^']++)";
        }
        if (prev == '`' && next == '`') {
            return "([^`]++)";
        }
        return "(.+?)";
    }
}
