package io.github.jaeseongs95.sonarkotranslator.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

class JsMessagesParserServiceTest {

    @Test
    void parsesMessagesBundleAndStripsTrailingExport() {
        JsMessagesParserService service = new JsMessagesParserService();
        String js = "var e={\"app.title\":\"SonarQube\",\"footer.help\":\"Help\"}; export { e as t }; \n";

        Map<String, String> parsed = service.parseMessagesBundle(js);

        assertEquals(2, parsed.size());
        assertEquals("SonarQube", parsed.get("app.title"));
        assertEquals("Help", parsed.get("footer.help"));
    }
}
