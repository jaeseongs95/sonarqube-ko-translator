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
        int i = regex.startsWith("(?s)") ? 4 : 0;
        int endLimit = regex.length() - 1;
        if (i + 1 >= endLimit || regex.charAt(i) != '^' || regex.charAt(endLimit) != '$') {
            return false;
        }
        i++;
        while (i < endLimit) {
            int next = consumeBodyAtom(regex, i, endLimit);
            if (next <= i) {
                return false;
            }
            i = next;
        }
        return i == endLimit;
    }

    private static int consumeBodyAtom(String regex, int i, int endLimit) {
        char ch = regex.charAt(i);
        if (ch == '\\') {
            if (regex.startsWith("\\Q", i)) {
                int next = consumeQuotedLiteral(regex, i);
                return next > 0 && next <= endLimit ? next : -1;
            }
            if (regex.startsWith("\\R", i)) {
                return i + 2 <= endLimit ? i + 2 : -1;
            }
            return (i + 1 < endLimit && isAllowedEscapedLiteral(regex.charAt(i + 1))) ? i + 2 : -1;
        }
        if (ch == '(') {
            int next = consumeSafeGroup(regex, i);
            return (next > i && next <= endLimit) ? next : -1;
        }
        return isRegexMeta(ch) ? -1 : i + 1;
    }

    private static int consumeQuotedLiteral(String regex, int i) {
        int end = regex.indexOf("\\E", i + 2);
        return end < 0 ? -1 : end + 2;
    }

    private static int consumeStopLiterals(String regex, int i) {
        int start = i;
        while (i < regex.length()) {
            if (regex.startsWith("\\Q", i)) {
                int next = consumeQuotedLiteral(regex, i);
                if (next < 0) {
                    return -1;
                }
                i = next;
            } else if (regex.startsWith("\\R", i)) {
                i += 2;
            } else {
                break;
            }
        }
        return i > start ? i : -1;
    }

    private static int consumeSafeGroup(String regex, int i) {
        if (regex.startsWith("(\\d++)", i)) {
            return i + 6;
        }
        if (regex.startsWith("(.++)", i)) {
            return i + 5;
        }
        if (regex.startsWith("([^", i)) {
            return consumeNegatedCharClassGroup(regex, i);
        }
        if (regex.startsWith("((?:(?!", i)) {
            int j = consumeStopLiterals(regex, i + 7);
            if (j < 0) {
                return -1;
            }
            if (j < regex.length() && regex.charAt(j) == '$') {
                j++;
            }
            return regex.startsWith(").)++)", j) ? j + 6 : -1;
        }
        return -1;
    }

    private static int consumeNegatedCharClassGroup(String regex, int i) {
        int j = i + 3;
        if (j >= regex.length() || regex.charAt(j) == ']') {
            return -1;
        }
        while (j < regex.length() && regex.charAt(j) != ']') {
            char c = regex.charAt(j);
            if (c == '\\') {
                if (j + 1 >= regex.length() || !isAllowedCharClassEscape(regex.charAt(j + 1))) {
                    return -1;
                }
                j += 2;
            } else if (c == '[') {
                return -1;
            } else {
                j++;
            }
        }
        return regex.startsWith("]++)", j) ? j + 4 : -1;
    }

    private static boolean isAllowedCharClassEscape(char c) {
        return c == 'r' || c == 'n' || c == 't'
                || c == '\\' || c == ']' || c == '[' || c == '^' || c == '-';
    }

    private static boolean isAllowedEscapedLiteral(char c) {
        return ".\\$^()[]{}*+?|/-".indexOf(c) >= 0;
    }

    private static boolean isRegexMeta(char c) {
        return "^$.*+?()[]{}|\\".indexOf(c) >= 0;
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
