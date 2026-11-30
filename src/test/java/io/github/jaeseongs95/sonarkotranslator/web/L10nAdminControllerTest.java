package io.github.jaeseongs95.sonarkotranslator.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.L10nCacheReader;
import io.github.jaeseongs95.sonarkotranslator.cache.L10nCacheReloader;
import io.github.jaeseongs95.sonarkotranslator.cache.SectionKey;
import jakarta.servlet.http.HttpServletRequest;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class L10nAdminControllerTest {

    @Test
    void allowsLoopbackAddressesAndRejectsExternalIp() {
        L10nCacheReader cacheReader = mock(L10nCacheReader.class);
        L10nCacheReloader cacheReloader = mock(L10nCacheReloader.class);
        CacheSnapshot snap = new CacheSnapshot(
                Map.of("java:S100", "제목"),
                Map.of(new SectionKey("java:S100", "how_to_fix", ""), "<p>내용</p>"),
                Map.of("dashboard.d1.name", "대시보드"),
                Map.of("core.ok", "확인"),
                Map.of(),
                Map.of(),
                OffsetDateTime.now()
        );
        when(cacheReloader.reload(true)).thenReturn(true);
        when(cacheReader.snapshot()).thenReturn(snap);

        L10nAdminController controller = new L10nAdminController(cacheReader, cacheReloader);

        for (String loopback : List.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1")) {
            HttpServletRequest req = mock(HttpServletRequest.class);
            when(req.getRemoteAddr()).thenReturn(loopback);
            ResponseEntity<Map<String, Object>> resp = controller.reload(req);
            assertEquals(HttpStatus.OK, resp.getStatusCode());
            assertEquals(Boolean.TRUE, resp.getBody().get("reloaded"));
            assertEquals(1, resp.getBody().get("ruleNames"));
            assertEquals(1, resp.getBody().get("uiMessages"));
            assertEquals(0, resp.getBody().get("issueMessages"));
            assertEquals(0, resp.getBody().get("issueTemplates"));
        }

        HttpServletRequest external = mock(HttpServletRequest.class);
        when(external.getRemoteAddr()).thenReturn("192.0.2.10");
        ResponseEntity<Map<String, Object>> forbidden = controller.reload(external);
        assertEquals(HttpStatus.FORBIDDEN, forbidden.getStatusCode());
    }
}
