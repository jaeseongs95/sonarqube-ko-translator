package io.github.jaeseongs95.sonarkotranslator;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SonarKoTranslatorApplicationTest {

    @Test
    void detectsCliInvocationFromArgs() {
        assertFalse(SonarKoTranslatorApplication.isCliInvocation(null));
        assertFalse(SonarKoTranslatorApplication.isCliInvocation(new String[0]));
        assertFalse(SonarKoTranslatorApplication.isCliInvocation(new String[]{null}));
        assertFalse(SonarKoTranslatorApplication.isCliInvocation(new String[]{"  "}));
        assertFalse(SonarKoTranslatorApplication.isCliInvocation(new String[]{"--server.port=9000"}));
        assertTrue(SonarKoTranslatorApplication.isCliInvocation(new String[]{"sync", "--scope", "rules"}));
    }
}
