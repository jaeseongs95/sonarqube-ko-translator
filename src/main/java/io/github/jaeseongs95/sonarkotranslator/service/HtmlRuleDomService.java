package io.github.jaeseongs95.sonarkotranslator.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.text.Segment;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenMaker;
import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.TokenTypes;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.springframework.stereotype.Service;

/**
 * Extracts translatable text segments and code-block comments from SonarQube HTML rule descriptions
 * using Jsoup (HTML5 DOM) and RSyntaxTextArea (language-aware lexer), and reconstructs the localized HTML.
 */
@Service
public class HtmlRuleDomService {

    public record SegmentItem(String id, String kind, String text) {
    }

    private record WrapperPair(String openTag, String closeTag, boolean innerTranslatable, String originalHtml) {
    }

    private record LineCommentSpan(int lineIndex, int startOffset, int endOffset, String prefix, String body, String suffix) {
    }

    private static final Pattern ASCII_WORD = Pattern.compile("[A-Za-z]{2,}");
    private static final Pattern BACKTICK_CODE = Pattern.compile("`([^`]+)`");
    private static final Pattern WRAPPER_MARKER = Pattern.compile("«T(\\d+)»(.*?)«/T\\1»", Pattern.DOTALL);
    private static final Pattern EMPTY_MARKER = Pattern.compile("«E(\\d+)»");

    private static final java.util.Set<String> PROTECTED_TAGS = java.util.Set.of(
            "pre", "code", "script", "style", "kbd", "samp"
    );
    private static final java.util.Set<String> SIMPLE_BLOCKS = java.util.Set.of(
            "p", "li", "h1", "h2", "h3", "h4", "h5", "h6",
            "td", "th", "dt", "dd", "figcaption", "blockquote", "summary"
    );
    private static final java.util.Set<String> NESTED_BREAKERS = java.util.Set.of(
            "p", "li", "h1", "h2", "h3", "h4", "h5", "h6",
            "td", "th", "dt", "dd", "figcaption", "blockquote", "summary",
            "pre", "ul", "ol", "table", "div", "section"
    );

    public static String segmentId(String kind, String text) {
        return HashUtils.sha256(kind + ":" + text);
    }

    public List<SegmentItem> extractFromHtml(String html, String language) {
        Map<String, SegmentItem> collected = new LinkedHashMap<>();
        if (html == null || html.isBlank() || !ASCII_WORD.matcher(html).find()) {
            return List.of();
        }
        Document doc = Jsoup.parseBodyFragment(html);
        doc.outputSettings().prettyPrint(false);
        Element root = doc.body();

        java.util.Set<Node> handledNodes = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        for (Element el : root.getAllElements()) {
            if (el == root) {
                continue;
            }
            if ("pre".equals(el.tagName())) {
                Element codeHolder = unwrapSingleCode(el);
                String codeText = codeHolder.wholeText();
                for (LineCommentSpan span : extractCommentSpans(codeText, language)) {
                    String id = segmentId("comment", span.body());
                    collected.putIfAbsent(id, new SegmentItem(id, "comment", span.body()));
                }
                markSubtreeHandled(el, handledNodes);
                continue;
            }
            if (isSimpleInlineBlock(el) && !hasProtectedAncestor(el)) {
                SerializedBlock sb = serializeBlock(el);
                if (hasTranslatableText(sb.serializedText())) {
                    String id = segmentId("body", sb.serializedText());
                    collected.putIfAbsent(id, new SegmentItem(id, "body", sb.serializedText()));
                }
                markSubtreeHandled(el, handledNodes);
            }
        }

        // Remaining standalone text nodes outside handled blocks and protected tags
        collectLooseTextNodes(root, handledNodes, node -> {
            String t = node.getWholeText();
            if (ASCII_WORD.matcher(t).find()) {
                String trimmed = t.trim();
                String id = segmentId("body", trimmed);
                collected.putIfAbsent(id, new SegmentItem(id, "body", trimmed));
            }
        });

        return new ArrayList<>(collected.values());
    }

    public String reconstructHtml(String html, String language, Map<String, String> koById) {
        if (html == null || html.isBlank() || koById == null || koById.isEmpty()) {
            return html;
        }
        Document doc = Jsoup.parseBodyFragment(html);
        doc.outputSettings().prettyPrint(false);
        Element root = doc.body();
        java.util.Set<Node> handledNodes = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        for (Element el : root.getAllElements()) {
            if (el == root) {
                continue;
            }
            if ("pre".equals(el.tagName())) {
                Element codeHolder = unwrapSingleCode(el);
                String codeText = codeHolder.wholeText();
                String updatedCode = replaceComments(codeText, language, koById);
                if (!updatedCode.equals(codeText)) {
                    codeHolder.text(updatedCode);
                }
                markSubtreeHandled(el, handledNodes);
                continue;
            }
            if (isSimpleInlineBlock(el) && !hasProtectedAncestor(el)) {
                SerializedBlock sb = serializeBlock(el);
                if (hasTranslatableText(sb.serializedText())) {
                    String id = segmentId("body", sb.serializedText());
                    String ko = koById.get(id);
                    if (ko != null && !ko.isBlank()) {
                        String restoredInner = restoreBlockHtml(ko, sb);
                        if (restoredInner != null) {
                            el.html(restoredInner);
                        } else {
                            // Safe fallback: translate only top-level TextNodes cleanly
                            translateDirectTextNodes(el, koById);
                        }
                    }
                }
                markSubtreeHandled(el, handledNodes);
            }
        }

        List<TextNode> looseNodes = new ArrayList<>();
        collectLooseTextNodes(root, handledNodes, looseNodes::add);
        for (TextNode tn : looseNodes) {
            String orig = tn.getWholeText();
            if (!ASCII_WORD.matcher(orig).find()) {
                continue;
            }
            String trimmed = orig.trim();
            String ko = koById.get(segmentId("body", trimmed));
            if (ko != null && !ko.isBlank()) {
                int leadEnd = 0;
                while (leadEnd < orig.length() && Character.isWhitespace(orig.charAt(leadEnd))) {
                    leadEnd++;
                }
                int trailStart = orig.length();
                while (trailStart > leadEnd && Character.isWhitespace(orig.charAt(trailStart - 1))) {
                    trailStart--;
                }
                tn.text(orig.substring(0, leadEnd) + ko.strip() + orig.substring(trailStart));
            }
        }

        return root.html();
    }

    private Element unwrapSingleCode(Element pre) {
        if (pre.childrenSize() == 1 && "code".equals(pre.child(0).tagName())) {
            return pre.child(0);
        }
        return pre;
    }

    private void markSubtreeHandled(Element el, java.util.Set<Node> handled) {
        handled.add(el);
        for (Node d : el.getAllElements()) {
            handled.add(d);
        }
        for (TextNode tn : el.textNodes()) {
            handled.add(tn);
        }
        el.traverse((node, _depth) -> handled.add(node));
    }

    private void collectLooseTextNodes(Element root, java.util.Set<Node> handled, java.util.function.Consumer<TextNode> consumer) {
        root.traverse((node, _depth) -> {
            if (node instanceof TextNode tn && !handled.contains(tn) && !hasProtectedAncestor(tn)) {
                consumer.accept(tn);
            }
        });
    }

    private void translateDirectTextNodes(Element el, Map<String, String> koById) {
        for (Node child : el.childNodes()) {
            if (child instanceof TextNode tn) {
                String t = tn.getWholeText();
                if (ASCII_WORD.matcher(t).find()) {
                    String ko = koById.get(segmentId("body", t.trim()));
                    if (ko != null && !ko.isBlank()) {
                        tn.text(ko);
                    }
                }
            }
        }
    }

    private boolean hasProtectedAncestor(Node node) {
        Node p = node.parentNode();
        while (p != null) {
            if (p instanceof Element pe && PROTECTED_TAGS.contains(pe.tagName())) {
                return true;
            }
            p = p.parentNode();
        }
        return false;
    }

    private boolean isSimpleInlineBlock(Element el) {
        if (!SIMPLE_BLOCKS.contains(el.tagName())) {
            return false;
        }
        for (Element desc : el.getAllElements()) {
            if (desc != el && NESTED_BREAKERS.contains(desc.tagName())) {
                return false;
            }
        }
        return true;
    }

    private record SerializedBlock(
            String serializedText,
            boolean usedBackticks,
            Map<String, String> inlineCodeOrigHtml,
            List<WrapperPair> wrappers,
            List<String> emptyElements
    ) {
    }

    private SerializedBlock serializeBlock(Element block) {
        boolean anyLiteralBacktick = false;
        for (TextNode tn : block.textNodes()) {
            if (tn.getWholeText().contains("`")) {
                anyLiteralBacktick = true;
                break;
            }
        }
        Map<String, String> inlineCodeOrigHtml = new LinkedHashMap<>();
        List<WrapperPair> wrappers = new ArrayList<>();
        List<String> empties = new ArrayList<>();
        StringBuilder sb = new StringBuilder();

        for (Node child : block.childNodes()) {
            if (child instanceof TextNode tn) {
                sb.append(tn.getWholeText());
            } else if (child instanceof Element ce) {
                if ("code".equals(ce.tagName()) && !anyLiteralBacktick && ce.childrenSize() == 0 && !ce.wholeText().contains("`") && ce.attributesSize() == 0) {
                    String codeText = ce.wholeText();
                    inlineCodeOrigHtml.put(codeText, ce.outerHtml());
                    sb.append('`').append(codeText).append('`');
                } else if (PROTECTED_TAGS.contains(ce.tagName()) || "br".equals(ce.tagName()) || "img".equals(ce.tagName())) {
                    int idx = empties.size();
                    empties.add(ce.outerHtml());
                    sb.append("«E").append(idx).append("»");
                } else if ("a".equals(ce.tagName()) && (ce.selectFirst("code,pre,kbd,samp") != null || ce.wholeText().isBlank() || ce.wholeText().strip().startsWith("http"))) {
                    int idx = empties.size();
                    empties.add(ce.outerHtml());
                    sb.append("«E").append(idx).append("»");
                } else if (ce.children().select("code,pre,kbd,samp,a,br").isEmpty() && ASCII_WORD.matcher(ce.wholeText()).find()) {
                    // Inline styling or link tag with translatable inner text: <a>, <em>, <strong>, <b>, <i>
                    String full = ce.outerHtml();
                    int gt = full.indexOf('>');
                    String openTag = full.substring(0, gt + 1);
                    String closeTag = "</" + ce.tagName() + ">";
                    int idx = wrappers.size();
                    wrappers.add(new WrapperPair(openTag, closeTag, true, full));
                    sb.append("«T").append(idx).append("»").append(ce.wholeText()).append("«/T").append(idx).append("»");
                } else {
                    int idx = empties.size();
                    empties.add(ce.outerHtml());
                    sb.append("«E").append(idx).append("»");
                }
            }
        }
        return new SerializedBlock(sb.toString(), !anyLiteralBacktick, inlineCodeOrigHtml, wrappers, empties);
    }

    private boolean hasTranslatableText(String serialized) {
        String plain = BACKTICK_CODE.matcher(serialized).replaceAll(" ");
        plain = EMPTY_MARKER.matcher(plain).replaceAll(" ");
        plain = plain.replaceAll("«/?T\\d+»", " ");
        return ASCII_WORD.matcher(plain).find();
    }

    private String restoreBlockHtml(String ko, SerializedBlock sb) {
        // 1. Validate empty element markers «E#»
        for (int i = 0; i < sb.emptyElements().size(); i++) {
            if (!ko.contains("«E" + i + "»")) {
                return null;
            }
        }
        // 2. Validate wrapper markers «T#»...«/T#»
        for (int i = 0; i < sb.wrappers().size(); i++) {
            if (!ko.contains("«T" + i + "»") || !ko.contains("«/T" + i + "»")) {
                return null;
            }
        }
        // 3. Validate backtick inline codes
        if (!sb.inlineCodeOrigHtml().isEmpty()) {
            Matcher bm = BACKTICK_CODE.matcher(ko);
            java.util.Set<String> found = new java.util.HashSet<>();
            while (bm.find()) {
                found.add(bm.group(1));
            }
            if (!found.containsAll(sb.inlineCodeOrigHtml().keySet())) {
                return null;
            }
        }

        // Escape plain text safely via TextNode, then substitute HTML fragments for tokens!
        // First replace backticks, wrappers, and empties via placeholder pass:
        String work = ko;
        List<String> htmlReplacements = new ArrayList<>();

        // Replace «E#»
        for (int i = 0; i < sb.emptyElements().size(); i++) {
            String ph = "\uFFF0H" + htmlReplacements.size() + "\uFFF1";
            htmlReplacements.add(sb.emptyElements().get(i));
            work = work.replace("«E" + i + "»", ph);
        }

        // Replace «T#»...«/T#»
        for (int i = 0; i < sb.wrappers().size(); i++) {
            WrapperPair wp = sb.wrappers().get(i);
            String openPh = "\uFFF0H" + htmlReplacements.size() + "\uFFF1";
            htmlReplacements.add(wp.openTag());
            String closePh = "\uFFF0H" + htmlReplacements.size() + "\uFFF1";
            htmlReplacements.add(wp.closeTag());
            work = work.replace("«T" + i + "»", openPh).replace("«/T" + i + "»", closePh);
        }

        // Replace `code` -> <code>...</code> for known inline codes
        if (!sb.inlineCodeOrigHtml().isEmpty()) {
            StringBuilder codeWork = new StringBuilder();
            Matcher bm = BACKTICK_CODE.matcher(work);
            while (bm.find()) {
                String codeKey = bm.group(1);
                String origCodeHtml = sb.inlineCodeOrigHtml().get(codeKey);
                if (origCodeHtml != null) {
                    String ph = "\uFFF0H" + htmlReplacements.size() + "\uFFF1";
                    htmlReplacements.add(origCodeHtml);
                    bm.appendReplacement(codeWork, Matcher.quoteReplacement(ph));
                } else {
                    // Translator wrapped something else in backticks; convert safely via Jsoup Element
                    Element c = new Element("code").text(codeKey);
                    String ph = "\uFFF0H" + htmlReplacements.size() + "\uFFF1";
                    htmlReplacements.add(c.outerHtml());
                    bm.appendReplacement(codeWork, Matcher.quoteReplacement(ph));
                }
            }
            bm.appendTail(codeWork);
            work = codeWork.toString();
        }

        // Escape remaining plain text parts using org.jsoup.nodes.Entities.escape(...)
        Pattern phPat = Pattern.compile("\uFFF0H(\\d+)\uFFF1");
        Matcher pm = phPat.matcher(work);
        StringBuilder out = new StringBuilder();
        int last = 0;
        Document.OutputSettings settings = new Document.OutputSettings().prettyPrint(false);
        while (pm.find()) {
            if (pm.start() > last) {
                out.append(org.jsoup.nodes.Entities.escape(work.substring(last, pm.start()), settings));
            }
            int idx = Integer.parseInt(pm.group(1));
            out.append(htmlReplacements.get(idx));
            last = pm.end();
        }
        if (last < work.length()) {
            out.append(org.jsoup.nodes.Entities.escape(work.substring(last), settings));
        }
        return out.toString();
    }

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

    private List<LineCommentSpan> extractCommentSpans(String code, String language) {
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

    private boolean isCommentToken(Token t) {
        return t.isComment()
                || t.getType() == TokenTypes.COMMENT_KEYWORD
                || t.getType() == TokenTypes.COMMENT_MARKUP;
    }

    private void addParsedCommentSpan(List<LineCommentSpan> out, int lineIdx, String line, int start, int end) {
        if (start < 0 || end > line.length() || start >= end) {
            return;
        }
        String raw = line.substring(start, end);
        // Skip shebangs or preprocessor-like lines
        String stripped = raw.stripLeading();
        if (stripped.startsWith("#!")) {
            return;
        }
        // Separate delimiter prefix/suffix cleanly so delimiters stay untouched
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
            // Continuation line inside /* ... */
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

        // Preserve leading/trailing spaces around body inside prefix/suffix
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
        // Skip standalone URL comments
        if (cleanBody.matches("^https?://\\S+$")) {
            return;
        }
        out.add(new LineCommentSpan(lineIdx, start, end, prefix, cleanBody, suffix));
    }

    private String replaceComments(String code, String language, Map<String, String> koById) {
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
                String ko = koById.get(segmentId("comment", sp.body()));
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
}
