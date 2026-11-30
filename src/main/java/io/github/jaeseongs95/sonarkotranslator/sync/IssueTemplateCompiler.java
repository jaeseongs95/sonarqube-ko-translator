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

    public IssueTemplateSpec compile(String ruleKey, String rawTemplate) {
        String cleaned = rawTemplate.replace("%n", " ").replaceAll("\\s++", " ").trim();
        StringBuilder normalized = new StringBuilder(cleaned.length() + 8);
        StringBuilder regex = new StringBuilder(cleaned.length() + 32).append('^');

        Matcher m = PLACEHOLDER.matcher(cleaned);
        int last = 0;
        int argIdx = 0;
        while (m.find()) {
            if (m.start() > last) {
                String lit = cleaned.substring(last, m.start());
                normalized.append(lit);
                regex.append(Pattern.quote(lit));
            }
            char prev = m.start() > 0 ? cleaned.charAt(m.start() - 1) : '\0';
            char next = m.end() < cleaned.length() ? cleaned.charAt(m.end()) : '\0';
            regex.append(captureGroupFor(prev, next));
            normalized.append('{').append(argIdx++).append('}');
            last = m.end();
        }
        if (last < cleaned.length()) {
            String lit = cleaned.substring(last);
            normalized.append(lit);
            regex.append(Pattern.quote(lit));
        }
        regex.append('$');

        String normStr = normalized.toString();
        int priority = Math.max(10, 100 - Math.min(50, normStr.length() / 4) + argIdx * 5);
        return new IssueTemplateSpec(ruleKey, normStr, regex.toString(), priority);
    }

    private static String captureGroupFor(char prev, char next) {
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
