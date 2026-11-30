package io.github.jaeseongs95.sonarkotranslator.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;
import org.springframework.stereotype.Service;

/**
 * Parses SonarQube frontend messages-*.js bundles using Mozilla Rhino without hand-rolled JS lexing.
 */
@Service
public class JsMessagesParserService {

    private static final Pattern EXPORT_START = Pattern.compile("var\\s+e\\s*=\\s*\\{");

    public Map<String, String> parseMessagesBundle(String jsContent) {
        Matcher m = EXPORT_START.matcher(jsContent);
        if (!m.find()) {
            throw new IllegalStateException("Could not locate 'var e={' in SonarQube messages bundle");
        }
        // Cut at the end of the `var e={...};` declaration if `export{e as t};` follows
        int objDeclStart = m.start();
        String tail = jsContent.substring(objDeclStart);

        try (Context cx = Context.enter()) {
            cx.setInterpretedMode(true);
            Scriptable scope = cx.initSafeStandardObjects();
            // Strip any ES module `export{...}` statement at the end before evaluating in Rhino script mode
            String scriptable = stripTrailingExport(tail);
            cx.evaluateString(scope, scriptable, "messages.js", 1, null);
            Object obj = scope.get("e", scope);
            if (!(obj instanceof Scriptable mapObj)) {
                throw new IllegalStateException("Evaluated 'e' is not a JS object");
            }
            Map<String, String> result = new LinkedHashMap<>();
            for (Object id : mapObj.getIds()) {
                String key = String.valueOf(id);
                Object val = (id instanceof Integer idx) ? mapObj.get(idx, mapObj) : mapObj.get(key, mapObj);
                if (val != null && val != Scriptable.NOT_FOUND) {
                    result.put(key, Context.toString(val));
                }
            }
            return result;
        }
    }

    private static String stripTrailingExport(String tail) {
        int end = tail.length();
        while (end > 0 && Character.isWhitespace(tail.charAt(end - 1))) {
            end--;
        }
        if (end > 0 && tail.charAt(end - 1) == ';') {
            end--;
            while (end > 0 && Character.isWhitespace(tail.charAt(end - 1))) {
                end--;
            }
        }
        if (end > 0 && tail.charAt(end - 1) == '}') {
            int open = tail.lastIndexOf('{', end - 1);
            if (open > 0) {
                int prefixEnd = open;
                while (prefixEnd > 0 && Character.isWhitespace(tail.charAt(prefixEnd - 1))) {
                    prefixEnd--;
                }
                if (prefixEnd >= 6 && tail.regionMatches(prefixEnd - 6, "export", 0, 6)) {
                    return tail.substring(0, prefixEnd - 6);
                }
            }
        }
        return tail;
    }
}
