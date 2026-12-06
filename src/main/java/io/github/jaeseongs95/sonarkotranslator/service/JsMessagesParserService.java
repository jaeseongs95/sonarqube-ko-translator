package io.github.jaeseongs95.sonarkotranslator.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.mozilla.javascript.CompilerEnvirons;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Parser;
import org.mozilla.javascript.Token;
import org.mozilla.javascript.ast.AbstractObjectProperty;
import org.mozilla.javascript.ast.Assignment;
import org.mozilla.javascript.ast.AstNode;
import org.mozilla.javascript.ast.AstRoot;
import org.mozilla.javascript.ast.InfixExpression;
import org.mozilla.javascript.ast.KeywordLiteral;
import org.mozilla.javascript.ast.Name;
import org.mozilla.javascript.ast.NumberLiteral;
import org.mozilla.javascript.ast.ObjectLiteral;
import org.mozilla.javascript.ast.ObjectProperty;
import org.mozilla.javascript.ast.StringLiteral;
import org.mozilla.javascript.ast.TemplateCharacters;
import org.mozilla.javascript.ast.TemplateLiteral;
import org.mozilla.javascript.ast.VariableDeclaration;
import org.mozilla.javascript.ast.VariableInitializer;
import org.springframework.stereotype.Service;

/**
 * Parses SonarQube frontend {@code messages-*.js} bundles via Mozilla Rhino AST parsing
 * without executing any JavaScript code.
 */
@Service
public class JsMessagesParserService {

    static final int MAX_JS_LENGTH = 16 * 1024 * 1024;
    private static final Pattern EXPORT_START = Pattern.compile("var\\s+e\\s*=\\s*\\{");

    public Map<String, String> parseMessagesBundle(String jsContent) {
        if (jsContent == null) {
            throw new IllegalArgumentException("jsContent must not be null");
        }
        if (jsContent.length() > MAX_JS_LENGTH) {
            throw new IllegalArgumentException("JS bundle exceeds maximum allowed length: " + MAX_JS_LENGTH);
        }
        Matcher m = EXPORT_START.matcher(jsContent);
        if (!m.find()) {
            throw new IllegalStateException("Could not locate 'var e={' in SonarQube messages bundle");
        }
        String tail = jsContent.substring(m.start());
        String scriptable = stripTrailingExport(tail);

        CompilerEnvirons env = new CompilerEnvirons();
        env.setLanguageVersion(Context.VERSION_ES6);
        env.setRecoverFromErrors(false);
        env.setReservedKeywordAsIdentifier(true);

        AstRoot root = new Parser(env).parse(scriptable, "messages.js", 1);
        ObjectLiteral objectLiteral = findMessagesObjectLiteral(root);
        if (objectLiteral == null) {
            throw new IllegalStateException("Could not extract 'var e={...}' object literal AST");
        }

        Map<String, String> result = new LinkedHashMap<>();
        for (AbstractObjectProperty propNode : objectLiteral.getElements()) {
            if (!(propNode instanceof ObjectProperty prop) || prop.isMethod()) {
                throw new IllegalStateException("Unsupported non-property entry in messages object literal");
            }
            String key = extractPropertyKey(prop.getKey());
            AstNode valueNode = prop.getValue();
            if (valueNode instanceof KeywordLiteral kw && kw.getType() == Token.NULL) {
                continue;
            }
            String value = extractStaticStringValue(valueNode);
            result.put(key, value);
        }
        return result;
    }

    private static ObjectLiteral findMessagesObjectLiteral(AstRoot root) {
        ObjectLiteral[] found = new ObjectLiteral[1];
        boolean[] reassigned = new boolean[1];
        root.visit(node -> {
            if (node instanceof VariableDeclaration vd) {
                for (VariableInitializer vi : vd.getVariables()) {
                    if (vi.getTarget() instanceof Name name && "e".equals(name.getIdentifier())) {
                        if (vi.getInitializer() instanceof ObjectLiteral ol) {
                            found[0] = ol;
                        } else {
                            reassigned[0] = true;
                        }
                    }
                }
            } else if (node instanceof Assignment assign
                    && assign.getLeft() instanceof Name name
                    && "e".equals(name.getIdentifier())) {
                reassigned[0] = true;
            }
            return true;
        });
        if (reassigned[0]) {
            throw new IllegalStateException("Binding 'e' was reassigned or initialized to a non-object value");
        }
        return found[0];
    }

    private static String extractPropertyKey(AstNode keyNode) {
        if (keyNode instanceof StringLiteral sl) {
            return sl.getValue();
        }
        if (keyNode instanceof Name name) {
            return name.getIdentifier();
        }
        if (keyNode instanceof NumberLiteral nl) {
            return nl.getValue();
        }
        throw new IllegalStateException("Unsupported property key AST node: " + keyNode.getClass().getSimpleName());
    }

    private static String extractStaticStringValue(AstNode valueNode) {
        if (valueNode instanceof StringLiteral sl) {
            return sl.getValue();
        }
        if (valueNode instanceof TemplateLiteral tl) {
            if (!tl.getSubstitutions().isEmpty()) {
                throw new IllegalStateException("Unsupported template interpolation in messages bundle");
            }
            StringBuilder sb = new StringBuilder();
            for (AstNode el : tl.getElements()) {
                if (!(el instanceof TemplateCharacters tc)) {
                    throw new IllegalStateException("Unsupported template element in messages bundle: "
                            + el.getClass().getSimpleName());
                }
                sb.append(tc.getValue());
            }
            return sb.toString();
        }
        if (valueNode instanceof NumberLiteral nl) {
            return nl.getValue();
        }
        if (valueNode instanceof InfixExpression infix && infix.getOperator() == Token.ADD) {
            return extractStaticStringValue(infix.getLeft()) + extractStaticStringValue(infix.getRight());
        }
        throw new IllegalStateException("Unsupported non-literal expression in messages bundle: "
                + (valueNode == null ? "null" : valueNode.getClass().getSimpleName()));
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
