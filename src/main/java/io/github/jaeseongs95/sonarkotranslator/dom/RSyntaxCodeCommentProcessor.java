package io.github.jaeseongs95.sonarkotranslator.dom;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.swing.text.Segment;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenMaker;
import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.TokenTypes;
import org.springframework.stereotype.Component;

/**
 * Language-aware code comment extractor and replacer backed by RSyntaxTextArea lexers.
 */
@Component
public class RSyntaxCodeCommentProcessor implements CodeCommentProcessor {

    private static final Pattern ASCII_WORD = Pattern.compile("[A-Za-z]{2,}");

    @Override
    public String mapSyntaxStyle(String language) {
        if (language == null) {
            return SyntaxConstants.SYNTAX_STYLE_JAVA;
        }
        return switch (language.toLowerCase(Locale.ROOT)) {
            case "java" -> SyntaxConstants.SYNTAX_STYLE_JAVA;
            case "js" -> SyntaxConstants.SYNTAX_STYLE_JAVASCRIPT;
            case "ts" -> SyntaxConstants.SYNTAX_STYLE_TYPESCRIPT;
            case "kotlin" -> SyntaxConstants.SYNTAX_STYLE_KOTLIN;
            case "php" -> SyntaxConstants.SYNTAX_STYLE_PHP;
            case "py", "ipynb" -> SyntaxConstants.SYNTAX_STYLE_PYTHON;
            case "cs" -> SyntaxConstants.SYNTAX_STYLE_CSHARP;
            case "go" -> SyntaxConstants.SYNTAX_STYLE_GO;
            case "vbnet" -> SyntaxConstants.SYNTAX_STYLE_VISUAL_BASIC;
            case "flex" -> SyntaxConstants.SYNTAX_STYLE_ACTIONSCRIPT;
            case "css" -> SyntaxConstants.SYNTAX_STYLE_CSS;
            case "web" -> SyntaxConstants.SYNTAX_STYLE_HTML;
            case "xml" -> SyntaxConstants.SYNTAX_STYLE_XML;
            case "docker" -> SyntaxConstants.SYNTAX_STYLE_DOCKERFILE;
            case "kubernetes", "cloudformation", "terraform" -> SyntaxConstants.SYNTAX_STYLE_YAML;
            case "azureresourcemanager" -> SyntaxConstants.SYNTAX_STYLE_JSON_WITH_COMMENTS;
            case "secrets", "text" -> SyntaxConstants.SYNTAX_STYLE_PROPERTIES_FILE;
            default -> SyntaxConstants.SYNTAX_STYLE_JAVA;
        };
    }

    @Override
    public List<LineCommentSpan> extractCommentSpans(String code, String language) {
        if (code == null || code.isBlank()) {
            return List.of();
        }
        String primaryStyle = mapSyntaxStyle(language);
        List<LineCommentSpan> spans = lexComments(code, primaryStyle);
        // PHP snippets in SonarQube often omit '<?php', keeping PHPTokenMaker in HTML mode
        if (spans.isEmpty() && "php".equalsIgnoreCase(language) && !code.contains("<?")) {
            List<LineCommentSpan> shifted = lexComments("<?php\n" + code, SyntaxConstants.SYNTAX_STYLE_PHP);
            spans = shifted.stream()
                    .filter(sp -> sp.lineIndex() > 0)
                    .map(sp -> new LineCommentSpan(sp.lineIndex() - 1, sp.startOffset(), sp.endOffset(), sp.prefix(), sp.body(), sp.suffix()))
                    .toList();
        }
        // Terraform HCL uses both '#' (YAML) and '//' / '/* ... */' (JS); fallback if primary yields none
        if (spans.isEmpty() && "terraform".equalsIgnoreCase(language)) {
            spans = lexComments(code, SyntaxConstants.SYNTAX_STYLE_JAVASCRIPT);
        }
        return spans;
    }

    @Override
    public String replaceComments(String code, String language, Map<String, String> koById) {
        List<LineCommentSpan> spans = extractCommentSpans(code, language);
        if (spans.isEmpty()) {
            return code;
        }
        String[] lines = code.split("\n", -1);
        Map<Integer, List<LineCommentSpan>> byLine = new LinkedHashMap<>();
        for (LineCommentSpan s : spans) {
            byLine.computeIfAbsent(s.lineIndex(), _k -> new ArrayList<>()).add(s);
        }
        boolean anyChanged = false;
        for (Map.Entry<Integer, List<LineCommentSpan>> entry : byLine.entrySet()) {
            int li = entry.getKey();
            String origLine = lines[li];
            List<LineCommentSpan> lineSpans = entry.getValue();
            StringBuilder sb = new StringBuilder();
            int cursor = 0;
            for (LineCommentSpan sp : lineSpans) {
                sb.append(origLine, cursor, sp.startOffset());
                String ko = koById.get(HtmlRuleDomService.segmentId("comment", sp.body()));
                if (ko != null && !ko.isBlank()) {
                    sb.append(sp.prefix()).append(ko.strip()).append(sp.suffix());
                    anyChanged = true;
                } else {
                    sb.append(origLine, sp.startOffset(), sp.endOffset());
                }
                cursor = sp.endOffset();
            }
            sb.append(origLine, cursor, origLine.length());
            lines[li] = sb.toString();
        }
        return anyChanged ? String.join("\n", lines) : code;
    }

    private List<LineCommentSpan> lexComments(String code, String syntaxStyle) {
        TokenMaker tm = TokenMakerFactory.getDefaultInstance().getTokenMaker(syntaxStyle);
        List<LineCommentSpan> spans = new ArrayList<>();
        String[] lines = code.split("\n", -1);
        int state = TokenTypes.NULL;

        for (int lineIdx = 0; lineIdx < lines.length; lineIdx++) {
            String line = lines[lineIdx];
            char[] chars = line.toCharArray();
            Segment seg = new Segment(chars, 0, chars.length);
            Token t = tm.getTokenList(seg, state, 0);

            int groupStart = -1;
            int groupEnd = -1;
            while (t != null && t.getType() != TokenTypes.NULL) {
                if (isCommentToken(t) || (groupStart >= 0 && t.isHyperlink())) {
                    int off = t.getOffset();
                    int end = off + t.length();
                    if (groupStart < 0) {
                        groupStart = off;
                        groupEnd = end;
                    } else if (off == groupEnd) {
                        groupEnd = end;
                    } else {
                        addParsedCommentSpan(spans, lineIdx, line, groupStart, groupEnd);
                        groupStart = off;
                        groupEnd = end;
                    }
                } else if (groupStart >= 0) {
                    addParsedCommentSpan(spans, lineIdx, line, groupStart, groupEnd);
                    groupStart = -1;
                    groupEnd = -1;
                }
                t = t.getNextToken();
            }
            if (groupStart >= 0) {
                addParsedCommentSpan(spans, lineIdx, line, groupStart, groupEnd);
            }
            state = tm.getLastTokenTypeOnLine(seg, state);
        }
        return spans;
    }

    private static boolean isCommentToken(Token t) {
        return t.isComment()
                || t.getType() == TokenTypes.COMMENT_KEYWORD
                || t.getType() == TokenTypes.COMMENT_MARKUP;
    }

    private static void addParsedCommentSpan(List<LineCommentSpan> out, int lineIdx, String line, int start, int end) {
        if (start < 0 || end > line.length() || start >= end) {
            return;
        }
        String raw = line.substring(start, end);
        String stripped = raw.stripLeading();
        if (stripped.startsWith("#!")) {
            return;
        }
        String prefix = "";
        String body = raw;
        String suffix = "";

        if (raw.startsWith("<!--")) {
            prefix = "<!--";
            body = raw.substring(4);
            if (body.endsWith("-->")) {
                body = body.substring(0, body.length() - 3);
                suffix = "-->";
            }
        } else if (raw.startsWith("/**")) {
            prefix = "/**";
            body = raw.substring(3);
            if (body.endsWith("*/")) {
                body = body.substring(0, body.length() - 2);
                suffix = "*/";
            }
        } else if (raw.startsWith("/*")) {
            prefix = "/*";
            body = raw.substring(2);
            if (body.endsWith("*/")) {
                body = body.substring(0, body.length() - 2);
                suffix = "*/";
            }
        } else if (raw.startsWith("///")) {
            prefix = "///";
            body = raw.substring(3);
        } else if (raw.startsWith("//")) {
            prefix = "//";
            body = raw.substring(2);
        } else if (raw.startsWith("--")) {
            prefix = "--";
            body = raw.substring(2);
        } else if (raw.startsWith("#")) {
            prefix = "#";
            body = raw.substring(1);
        } else if (raw.startsWith("*")) {
            prefix = "*";
            body = raw.substring(1);
            if (body.endsWith("*/")) {
                body = body.substring(0, body.length() - 2);
                suffix = "*/";
            }
        } else if (raw.endsWith("*/")) {
            body = raw.substring(0, raw.length() - 2);
            suffix = "*/";
        } else if (raw.endsWith("-->")) {
            body = raw.substring(0, raw.length() - 3);
            suffix = "-->";
        }

        int lead = 0;
        while (lead < body.length() && Character.isWhitespace(body.charAt(lead))) {
            lead++;
        }
        int trail = body.length();
        while (trail > lead && Character.isWhitespace(body.charAt(trail - 1))) {
            trail--;
        }
        prefix = prefix + body.substring(0, lead);
        suffix = body.substring(trail) + suffix;
        String cleanBody = body.substring(lead, trail);

        if (cleanBody.isEmpty() || !ASCII_WORD.matcher(cleanBody).find()) {
            return;
        }
        if (cleanBody.matches("^https?://\\S+$")) {
            return;
        }
        out.add(new LineCommentSpan(lineIdx, start, end, prefix, cleanBody, suffix));
    }
}
