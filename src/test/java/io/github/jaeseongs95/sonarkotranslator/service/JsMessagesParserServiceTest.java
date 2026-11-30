package io.github.jaeseongs95.sonarkotranslator.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import org.junit.jupiter.api.Test;

class JsMessagesParserServiceTest {

    private final JsMessagesParserService service = new JsMessagesParserService();

    @Test
    void parsesMessagesBundleAcrossExportVariantsAndArrays() {
        String withSemicolon = "/*hdr*/var e={\"app.title\":\"SonarQube\",\"0\":\"zero\",empty:null}; export { e as t }  ; \n";
        Map<String, String> m1 = service.parseMessagesBundle(withSemicolon);
        assertEquals("SonarQube", m1.get("app.title"));
        assertEquals("zero", m1.get("0"));

        String withoutSemicolon = "var e={\"k1\":\"v1\"} export{e as default}";
        assertEquals("v1", service.parseMessagesBundle(withoutSemicolon).get("k1"));

        String noExport = "var e={\"k2\":\"v2\"};";
        assertEquals("v2", service.parseMessagesBundle(noExport).get("k2"));

        String trailingNonBrace = "var e={\"k4\":\"v4\"}; 1;";
        assertEquals("v4", service.parseMessagesBundle(trailingNonBrace).get("k4"));

        String nonExportBraces = "var e={\"k3\":\"v3\"}; other{x}";
        assertThrows(Exception.class, () -> service.parseMessagesBundle(nonExportBraces));
    }

    @Test
    void rejectsMissingOrNonObjectBinding() {
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("console.log('none')"));
        assertThrows(IllegalStateException.class, () -> service.parseMessagesBundle("var e={}; e=123;"));
    }
}
