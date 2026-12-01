package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.CompiledIssueTemplate;
import io.github.jaeseongs95.sonarkotranslator.cache.IssueMsgKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Translates issue and hotspot messages using Tier 1 exact lookup and Tier 2 template matching,
 * remapping SonarQube {@code messageFormattings} character spans cleanly.
 */
@Component
public class IssueMessageTranslator {

    static final int MAX_TEMPLATE_MESSAGE_LENGTH = 4096;

    public record FormattingSpan(int start, int end, String type) {
    }

    public record TranslatedMessage(String text, List<FormattingSpan> remappedFormattings) {
    }

    private record RenderedTemplate(String text, Map<Integer, int[]> groupOutSpans) {
    }

    public TranslatedMessage translate(String ruleKey, String srcMessage, ArrayNode formattingsNode, CacheSnapshot snap) {
        if (srcMessage == null || srcMessage.isBlank() || snap == null || snap.isEmpty()) {
            return null;
        }
        String rk = ruleKey == null ? "" : ruleKey;

        // Tier 1: exact message lookup
        String exact = snap.issueMessages().get(new IssueMsgKey(rk, srcMessage));
        if (exact == null && !"*".equals(rk)) {
            exact = snap.issueMessages().get(new IssueMsgKey("*", srcMessage));
        }
        if (exact != null && !exact.isBlank()) {
            return new TranslatedMessage(exact, remapFormattings(srcMessage, exact, formattingsNode, null, Map.of()));
        }

        // Tier 2: rule-scoped templates, then wildcard rule templates
        TranslatedMessage byRule = tryTemplates(snap.issueTemplates().get(rk), srcMessage, formattingsNode);
        if (byRule != null) {
            return byRule;
        }
        if (!"*".equals(rk)) {
            return tryTemplates(snap.issueTemplates().get("*"), srcMessage, formattingsNode);
        }
        return null;
    }

    public boolean applyMessageField(ObjectNode node, String msgField, String fmtField, String ruleKey, CacheSnapshot snap) {
        String srcMsg = node.path(msgField).asString(null);
        if (srcMsg == null || srcMsg.isBlank()) {
            return false;
        }
        ArrayNode fmtArr = node.get(fmtField) instanceof ArrayNode arr ? arr : null;
        TranslatedMessage translated = translate(ruleKey, srcMsg, fmtArr, snap);
        if (translated == null || translated.text().equals(srcMsg)) {
            return false;
        }
        node.put(msgField, translated.text());
        if (fmtArr != null) {
            fmtArr.removeAll();
            for (FormattingSpan sp : translated.remappedFormattings()) {
                fmtArr.addObject()
                        .put("start", sp.start())
                        .put("end", sp.end())
                        .put("type", sp.type());
            }
        }
        return true;
    }

    public boolean translateFlows(ObjectNode parent, String ruleKey, CacheSnapshot snap) {
        if (!(parent.get("flows") instanceof ArrayNode flows)) {
            return false;
        }
        boolean changed = false;
        for (JsonNode flowNode : flows) {
            if (flowNode instanceof ObjectNode flowObj && flowObj.get("locations") instanceof ArrayNode locations) {
                for (JsonNode locNode : locations) {
                    if (locNode instanceof ObjectNode locObj
                            && applyMessageField(locObj, "msg", "msgFormattings", ruleKey, snap)) {
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    private TranslatedMessage tryTemplates(List<CompiledIssueTemplate> candidates, String srcMessage, ArrayNode formattingsNode) {
        if (candidates == null || candidates.isEmpty() || srcMessage.length() > MAX_TEMPLATE_MESSAGE_LENGTH) {
            return null;
        }
        for (CompiledIssueTemplate tpl : candidates) {
            Matcher m = tpl.pattern().matcher(srcMessage);
            if (m.matches()) {
                RenderedTemplate rendered = renderTemplate(tpl.koTemplate(), m);
                List<FormattingSpan> spans = remapFormattings(
                        srcMessage, rendered.text(), formattingsNode, m, rendered.groupOutSpans()
                );
                return new TranslatedMessage(rendered.text(), spans);
            }
        }
        return null;
    }

    private static RenderedTemplate renderTemplate(String koTemplate, Matcher matcher) {
        StringBuilder sb = new StringBuilder(koTemplate.length() + 32);
        Map<Integer, int[]> groupOutSpans = new HashMap<>();
        int groupCount = matcher.groupCount();
        int len = koTemplate.length();
        for (int i = 0; i < len; i++) {
            char ch = koTemplate.charAt(i);
            if (ch == '$' && i + 1 < len && Character.isDigit(koTemplate.charAt(i + 1))) {
                int j = i + 1;
                while (j < len && Character.isDigit(koTemplate.charAt(j))) {
                    j++;
                }
                int idx = Integer.parseInt(koTemplate.substring(i + 1, j));
                if (idx >= 1 && idx <= groupCount) {
                    String val = matcher.group(idx);
                    int outStart = sb.length();
                    if (val != null) {
                        sb.append(val);
                    }
                    groupOutSpans.putIfAbsent(idx, new int[]{outStart, sb.length()});
                    i = j - 1;
                    continue;
                }
            }
            sb.append(ch);
        }
        return new RenderedTemplate(sb.toString(), groupOutSpans);
    }

    private static List<FormattingSpan> remapFormattings(
            String srcMessage,
            String koMessage,
            ArrayNode formattingsNode,
            Matcher matcher,
            Map<Integer, int[]> groupOutSpans
    ) {
        if (formattingsNode == null || formattingsNode.isEmpty()) {
            return List.of();
        }
        List<FormattingSpan> remapped = new ArrayList<>(formattingsNode.size());
        Set<Integer> usedGroups = new HashSet<>();
        int cursor = 0;

        for (JsonNode f : formattingsNode) {
            int origStart = f.path("start").asInt(-1);
            int origEnd = f.path("end").asInt(-1);
            String type = f.path("type").asString("");
            if (origStart < 0 || origEnd <= origStart || origEnd > srcMessage.length() || type.isEmpty()) {
                continue;
            }
            String origSub = srcMessage.substring(origStart, origEnd);
            int[] found = findSpanInOutput(origStart, origEnd, origSub, koMessage, matcher, groupOutSpans, usedGroups, cursor);
            if (found != null) {
                remapped.add(new FormattingSpan(found[0], found[1], type));
                if (found[1] > cursor) {
                    cursor = found[1];
                }
            }
        }
        return remapped;
    }

    private static int[] findSpanInOutput(
            int origStart,
            int origEnd,
            String origSub,
            String koMessage,
            Matcher matcher,
            Map<Integer, int[]> groupOutSpans,
            Set<Integer> usedGroups,
            int cursor
    ) {
        if (matcher != null) {
            for (int g = 1; g <= matcher.groupCount(); g++) {
                if (usedGroups.contains(g)) {
                    continue;
                }
                int gs = matcher.start(g);
                int ge = matcher.end(g);
                int[] outSpan = groupOutSpans.get(g);
                if (gs >= 0 && outSpan != null && origStart >= gs && origEnd <= ge) {
                    int relStart = origStart - gs;
                    int newStart = outSpan[0] + relStart;
                    int newEnd = newStart + origSub.length();
                    if (newEnd <= outSpan[1]) {
                        usedGroups.add(g);
                        return new int[]{newStart, newEnd};
                    }
                }
            }
        }
        int idx = koMessage.indexOf(origSub, cursor);
        if (idx < 0) {
            idx = koMessage.indexOf(origSub);
        }
        return idx >= 0 ? new int[]{idx, idx + origSub.length()} : null;
    }
}
