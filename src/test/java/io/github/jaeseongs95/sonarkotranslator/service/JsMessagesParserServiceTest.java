package io.github.jaeseongs95.sonarkotranslator.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class JsMessagesParserServiceTest {

    private final JsMessagesParserService service = new JsMessagesParserService();

    @Test
    void parsesMessagesBundleAcrossExportVariantsAndStaticConcat() {
        String withSemicolon = "/*hdr*/var e={\"app.title\":\"SonarQube\",\"0\":\"zero\",empty:null,concat:\"a\"+\"b\",2:42}; export { e as t }  ; \n";
        Map<String, String> m1 = service.parseMessagesBundle(withSemicolon);
        assertEquals("SonarQube", m1.get("app.title"));
        assertEquals("zero", m1.get("0"));
        assertEquals("ab", m1.get("concat"));
        assertEquals("42", m1.get("2"));
        assertFalse(m1.containsKey("empty"));

        String templateLiterals = "/*! licenses */\nvar e={about:`About`,about_x:`About {x}`,\"multi.line\":`Line 1\\nLine 2`,concat:`a`+`b`};export{e as t};";
        Map<String, String> mt = service.parseMessagesBundle(templateLiterals);
        assertEquals("About", mt.get("about"));
        assertEquals("About {x}", mt.get("about_x"));
        assertEquals("Line 1\nLine 2", mt.get("multi.line"));
        assertEquals("ab", mt.get("concat"));

        String withoutSemicolon = "var e={\"k1\":\"v1\"} export{e as default}  ";
        assertEquals("v1", service.parseMessagesBundle(withoutSemicolon).get("k1"));

        String trailingSpaceNoSemi = "var e={\"k1\":\"v1\"} export { e as t }";
        assertEquals("v1", service.parseMessagesBundle(trailingSpaceNoSemi).get("k1"));

        String destructuringBeforeE = "var {x}={x:1}; var e={\"k2\":\"v2\"};";
        assertEquals("v2", service.parseMessagesBundle(destructuringBeforeE).get("k2"));

        String trailingNonBrace = "var e={\"k4\":\"v4\"}; 1;";
        assertEquals("v4", service.parseMessagesBundle(trailingNonBrace).get("k4"));

        String nonExportBraces = "var e={\"k3\":\"v3\"}; other{x}";
        assertThrows(Exception.class, () -> service.parseMessagesBundle(nonExportBraces));

        String shortPrefixBrace = "var e={\"k5\":\"v5\"}; x{y}";
        assertThrows(Exception.class, () -> service.parseMessagesBundle(shortPrefixBrace));
    }

    @Test
    void rejectsMaliciousCallsLoopsAndNonLiteralAstWithoutExecution() {
        AtomicBoolean invoked = new AtomicBoolean(false);
        String infiniteLoopValue = "var e={\"k\":(function(){while(true){}; return 'x';})()};";
        assertTimeoutPreemptively(Duration.ofSeconds(1), () ->
                assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle(infiniteLoopValue))
        );
        assertFalse(invoked.get());

        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e={\"k\":`hello ${foo()}`};"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e={\"k\":foo()};"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e={m(){return 'x';}};"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e={[\"dyn\"]:\"v\"};"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e={\"k\":{}};"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e={\"k\":true};"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e={\"k\":\"a\"-\"b\"};"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e=123;"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e={}; e=123;"));
        assertEquals("yes", service.parseMessagesBundle("var other=1; other=2; var e={\"ok\":\"yes\"}").get("ok"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var x={}; console.log('none');"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var other={\"a\":\"b\"}; var e=\"not-obj\";"));
        assertThrows(IllegalArgumentException.class, () -> service.parseMessagesBundle(null));
        assertThrows(IllegalArgumentException.class,
                () -> service.parseMessagesBundle(" ".repeat(JsMessagesParserService.MAX_JS_LENGTH + 1)));
    }
}
