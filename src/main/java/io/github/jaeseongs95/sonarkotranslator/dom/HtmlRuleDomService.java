package io.github.jaeseongs95.sonarkotranslator.dom;

import io.github.jaeseongs95.sonarkotranslator.service.HashUtils;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Entities;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Extracts translatable text segments and code-block comments from SonarQube HTML rule descriptions
 * using Jsoup (HTML5 DOM) and delegates code comment lexing to {@link CodeCommentProcessor}.
 */
@Service
public class HtmlRuleDomService {

    private record WrapperPair(String openTag, String closeTag) {
    }

    private record SerializedBlock(
            String serializedText,
            Map<String, String> inlineCodeOrigHtml,
            List<WrapperPair> wrappers,
            List<String> emptyElements
    ) {
    }

    private static final Pattern ASCII_WORD = Pattern.compile("[A-Za-z]{2,}");
    private static final Pattern BACKTICK_CODE = Pattern.compile("`([^`]+)`");
    private static final Pattern WRAPPER_MARKER = Pattern.compile("«/?T\\d+»");
    private static final Pattern EMPTY_MARKER = Pattern.compile("«E(\\d+)»");

    private static final Set<String> PROTECTED_TAGS = Set.of(
            "pre", "code", "script", "style", "kbd", "samp"
    );
    private static final Set<String> SIMPLE_BLOCKS = Set.of(
            "p", "li", "h1", "h2", "h3", "h4", "h5", "h6",
            "td", "th", "dt", "dd", "figcaption", "blockquote", "summary"
    );
    private static final Set<String> NESTED_BREAKERS = Set.of(
            "p", "li", "h1", "h2", "h3", "h4", "h5", "h6",
            "td", "th", "dt", "dd", "figcaption", "blockquote", "summary",
            "pre", "ul", "ol", "table", "div", "section"
    );

    private final CodeCommentProcessor commentProcessor;

    public HtmlRuleDomService() {
        this(new RSyntaxCodeCommentProcessor());
    }

    @Autowired
    public HtmlRuleDomService(CodeCommentProcessor commentProcessor) {
        this.commentProcessor = commentProcessor;
    }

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

        Set<Node> handledNodes = Collections.newSetFromMap(new IdentityHashMap<>());

        for (Element el : root.getAllElements()) {
            if (el == root) {
                continue;
            }
            if ("pre".equals(el.tagName())) {
                Element codeHolder = unwrapSingleCode(el);
                String codeText = codeHolder.wholeText();
                for (LineCommentSpan span : commentProcessor.extractCommentSpans(codeText, language)) {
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
        Set<Node> handledNodes = Collections.newSetFromMap(new IdentityHashMap<>());

        for (Element el : root.getAllElements()) {
            if (el == root) {
                continue;
            }
            if ("pre".equals(el.tagName())) {
                Element codeHolder = unwrapSingleCode(el);
                String codeText = codeHolder.wholeText();
                String updatedCode = commentProcessor.replaceComments(codeText, language, koById);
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
            String ko = koById.get(segmentId("body", orig.trim()));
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

    private static Element unwrapSingleCode(Element pre) {
        if (pre.childrenSize() == 1 && "code".equals(pre.child(0).tagName())) {
            return pre.child(0);
        }
        return pre;
    }

    private static void markSubtreeHandled(Element el, Set<Node> handled) {
        handled.add(el);
        handled.addAll(el.getAllElements());
        handled.addAll(el.textNodes());
        el.traverse((node, _depth) -> handled.add(node));
    }

    private static void collectLooseTextNodes(Element root, Set<Node> handled, Consumer<TextNode> consumer) {
        root.traverse((node, _depth) -> {
            if (node instanceof TextNode tn && !handled.contains(tn) && !hasProtectedAncestor(tn)) {
                consumer.accept(tn);
            }
        });
    }

    private static void translateDirectTextNodes(Element el, Map<String, String> koById) {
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

    private static boolean hasProtectedAncestor(Node node) {
        Node p = node.parentNode();
        while (p != null) {
            if (p instanceof Element pe && PROTECTED_TAGS.contains(pe.tagName())) {
                return true;
            }
            p = p.parentNode();
        }
        return false;
    }

    private static boolean isSimpleInlineBlock(Element el) {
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

    private static SerializedBlock serializeBlock(Element block) {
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
                    String full = ce.outerHtml();
                    int gt = full.indexOf('>');
                    String openTag = full.substring(0, gt + 1);
                    String closeTag = "</" + ce.tagName() + ">";
                    int idx = wrappers.size();
                    wrappers.add(new WrapperPair(openTag, closeTag));
                    sb.append("«T").append(idx).append("»").append(ce.wholeText()).append("«/T").append(idx).append("»");
                } else {
                    int idx = empties.size();
                    empties.add(ce.outerHtml());
                    sb.append("«E").append(idx).append("»");
                }
            }
        }
        return new SerializedBlock(sb.toString(), inlineCodeOrigHtml, wrappers, empties);
    }

    private static boolean hasTranslatableText(String serialized) {
        String plain = BACKTICK_CODE.matcher(serialized).replaceAll(" ");
        plain = EMPTY_MARKER.matcher(plain).replaceAll(" ");
        plain = WRAPPER_MARKER.matcher(plain).replaceAll(" ");
        return ASCII_WORD.matcher(plain).find();
    }

    private static String restoreBlockHtml(String ko, SerializedBlock sb) {
        for (int i = 0; i < sb.emptyElements().size(); i++) {
            if (!ko.contains("«E" + i + "»")) {
                return null;
            }
        }
        for (int i = 0; i < sb.wrappers().size(); i++) {
            if (!ko.contains("«T" + i + "»") || !ko.contains("«/T" + i + "»")) {
                return null;
            }
        }
        if (!sb.inlineCodeOrigHtml().isEmpty()) {
            Matcher bm = BACKTICK_CODE.matcher(ko);
            Set<String> found = new HashSet<>();
            while (bm.find()) {
                found.add(bm.group(1));
            }
            if (!found.containsAll(sb.inlineCodeOrigHtml().keySet())) {
                return null;
            }
        }

        String work = ko;
        List<String> htmlReplacements = new ArrayList<>();

        for (int i = 0; i < sb.emptyElements().size(); i++) {
            String ph = "\uFFF0H" + htmlReplacements.size() + "\uFFF1";
            htmlReplacements.add(sb.emptyElements().get(i));
            work = work.replace("«E" + i + "»", ph);
        }

        for (int i = 0; i < sb.wrappers().size(); i++) {
            WrapperPair wp = sb.wrappers().get(i);
            String openPh = "\uFFF0H" + htmlReplacements.size() + "\uFFF1";
            htmlReplacements.add(wp.openTag());
            String closePh = "\uFFF0H" + htmlReplacements.size() + "\uFFF1";
            htmlReplacements.add(wp.closeTag());
            work = work.replace("«T" + i + "»", openPh).replace("«/T" + i + "»", closePh);
        }

        if (!sb.inlineCodeOrigHtml().isEmpty()) {
            StringBuilder codeWork = new StringBuilder();
            Matcher bm = BACKTICK_CODE.matcher(work);
            while (bm.find()) {
                String codeKey = bm.group(1);
                String origCodeHtml = sb.inlineCodeOrigHtml().get(codeKey);
                String ph = "\uFFF0H" + htmlReplacements.size() + "\uFFF1";
                htmlReplacements.add(origCodeHtml != null ? origCodeHtml : new Element("code").text(codeKey).outerHtml());
                bm.appendReplacement(codeWork, Matcher.quoteReplacement(ph));
            }
            bm.appendTail(codeWork);
            work = codeWork.toString();
        }

        Pattern phPat = Pattern.compile("\uFFF0H(\\d+)\uFFF1");
        Matcher pm = phPat.matcher(work);
        StringBuilder out = new StringBuilder();
        int last = 0;
        Document.OutputSettings settings = new Document.OutputSettings().prettyPrint(false);
        while (pm.find()) {
            if (pm.start() > last) {
                out.append(Entities.escape(work.substring(last, pm.start()), settings));
            }
            int idx = Integer.parseInt(pm.group(1));
            out.append(htmlReplacements.get(idx));
            last = pm.end();
        }
        if (last < work.length()) {
            out.append(Entities.escape(work.substring(last), settings));
        }
        return out.toString();
    }
}
