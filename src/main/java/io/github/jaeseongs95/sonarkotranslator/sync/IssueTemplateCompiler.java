package io.github.jaeseongs95.sonarkotranslator.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Normalizes analyzer issue and warning message format strings into ordered placeholders
 * ({@code {0}, {1}, ...}) and compiles linear-time, zero-backtracking possessive regular expressions.
 */
@Component
public class IssueTemplateCompiler {

    private static final Pattern PLACEHOLDER =
            Pattern.compile("%(?:[1-9]\\d*\\$)?[sd]|\\{\\d++\\}|\\{\\{[A-Za-z0-9_.-]++\\}\\}");
    private static final Pattern WARNING_PLACEHOLDER =
            Pattern.compile("%(?:[1-9]\\d*\\$)?[sdf]|\\{\\d++\\}|\\{\\{[A-Za-z0-9_.-]++\\}\\}");

    private record TokenSpan(int start, int end, boolean digitsOnly) {
    }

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

    public static boolean isLinearSafeRegex(String regex) {
        if (regex == null || regex.isBlank()) {
            return false;
        }
        String outsideLiterals = stripQuotedLiterals(regex);
        return !outsideLiterals.contains("(.+?)")
                && !outsideLiterals.contains("(.*?)")
                && !outsideLiterals.contains("(.+)")
                && !outsideLiterals.contains("(.*)");
    }

    private static String stripQuotedLiterals(String regex) {
        StringBuilder sb = new StringBuilder(regex.length());
        int i = 0;
        while (i < regex.length()) {
            int qStart = regex.indexOf("\\Q", i);
            if (qStart < 0) {
                sb.append(regex, i, regex.length());
                break;
            }
            sb.append(regex, i, qStart);
            int qEnd = regex.indexOf("\\E", qStart + 2);
            if (qEnd < 0) {
                break;
            }
            i = qEnd + 2;
        }
        return sb.toString();
    }

    private static IssueTemplateSpec compileNormalized(
            String ruleKey,
            String cleaned,
            Pattern placeholderPattern,
            String regexPrefix,
            String lineBreakRegex,
            int lengthDivisor
    ) {
        List<TokenSpan> tokens = collectCollapsedTokens(cleaned, placeholderPattern);
        StringBuilder normalized = new StringBuilder(cleaned.length() + 8);
        StringBuilder regex = new StringBuilder(cleaned.length() + 32).append(regexPrefix).append('^');

        int last = 0;
        for (int i = 0; i < tokens.size(); i++) {
            TokenSpan token = tokens.get(i);
            if (token.start() > last) {
                String lit = cleaned.substring(last, token.start());
                normalized.append(lit);
                appendLiteralRegex(regex, lit, lineBreakRegex);
            }
            char prev = token.start() > 0 ? cleaned.charAt(token.start() - 1) : '\0';
            char next = token.end() < cleaned.length() ? cleaned.charAt(token.end()) : '\0';
            boolean isLastPlaceholder = (i == tokens.size() - 1);
            int nextLitEnd = isLastPlaceholder ? cleaned.length() : tokens.get(i + 1).start();
            String nextLit = cleaned.substring(token.end(), nextLitEnd);

            regex.append(captureGroupFor(token.digitsOnly(), prev, next, nextLit, isLastPlaceholder, lineBreakRegex));
            normalized.append('{').append(i).append('}');
            last = token.end();
        }
        if (last < cleaned.length()) {
            String lit = cleaned.substring(last);
            normalized.append(lit);
            appendLiteralRegex(regex, lit, lineBreakRegex);
        }
        regex.append('$');

        String normStr = normalized.toString();
        int priority = Math.max(10, 100 - Math.min(50, normStr.length() / lengthDivisor) + tokens.size() * 5);
        return new IssueTemplateSpec(ruleKey, normStr, regex.toString(), priority);
    }

    private static List<TokenSpan> collectCollapsedTokens(String cleaned, Pattern placeholderPattern) {
        List<TokenSpan> tokens = new ArrayList<>();
        Matcher m = placeholderPattern.matcher(cleaned);
        while (m.find()) {
            String grp = m.group();
            boolean digitsOnly = grp.startsWith("%") && grp.endsWith("d");
            if (!tokens.isEmpty() && tokens.getLast().end() == m.start()) {
                TokenSpan prev = tokens.removeLast();
                tokens.add(new TokenSpan(prev.start(), m.end(), prev.digitsOnly() && digitsOnly));
            } else {
                tokens.add(new TokenSpan(m.start(), m.end(), digitsOnly));
            }
        }
        return tokens;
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

    private static String captureGroupFor(
            boolean digitsOnly,
            char prev,
            char next,
            String nextLit,
            boolean isLastPlaceholder,
            String lineBreakRegex
    ) {
        if (digitsOnly) {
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
        if (nextLit.isEmpty()) {
            return "(.++)";
        }
        if ("\\n".equals(lineBreakRegex) && nextLit.startsWith("\n")) {
            return "([^\\r\\n]++)";
        }
        if (isLastPlaceholder) {
            StringBuilder litPattern = new StringBuilder(nextLit.length() + 16);
            appendLiteralRegex(litPattern, nextLit, lineBreakRegex);
            return "((?:(?!" + litPattern + "$).)++)";
        }
        if (nextLit.length() == 1) {
            return "([^" + escapeCharClassChar(nextLit.charAt(0)) + "]++)";
        }
        int nl = nextLit.indexOf('\n');
        String stopLit = nl > 0 ? nextLit.substring(0, nl) : nextLit;
        return "((?:(?!" + Pattern.quote(stopLit) + ").)++)";
    }

    private static String escapeCharClassChar(char c) {
        if (c == '\\' || c == ']' || c == '[' || c == '^' || c == '-') {
            return "\\" + c;
        }
        return String.valueOf(c);
    }
}
