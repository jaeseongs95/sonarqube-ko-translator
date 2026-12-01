package io.github.jaeseongs95.sonarkotranslator.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class L10nAdminControllerTest {

    @Test
    void allowsDirectLoopbackAndRejectsExternalOrForwardedRequests() throws Exception {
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
        assertEquals(HttpStatus.FORBIDDEN, controller.reload(external).getStatusCode());

        assertFalse(LoopbackAccessFilter.isDirectLoopback(null));
        assertTrue(LoopbackAccessFilter.isProtectedPath("/_l10n"));
        assertTrue(LoopbackAccessFilter.isProtectedPath("/_l10n/reload"));
        assertTrue(LoopbackAccessFilter.isProtectedPath("/actuator"));
        assertTrue(LoopbackAccessFilter.isProtectedPath("/actuator/health"));
        assertFalse(LoopbackAccessFilter.isProtectedPath("/api/rules/show"));

        for (String header : List.of("Forwarded", "X-Forwarded-For", "X-Real-IP", "X-Forwarded-Host", "X-Forwarded-Proto", "Via")) {
            MockHttpServletRequest proxied = new MockHttpServletRequest("POST", "/_l10n/reload");
            proxied.setRemoteAddr("127.0.0.1");
            proxied.addHeader(header, "203.0.113.5");
            assertEquals(HttpStatus.FORBIDDEN, controller.reload(proxied).getStatusCode());
        }

        // Exercise LoopbackAccessFilter directly
        LoopbackAccessFilter filter = new LoopbackAccessFilter();
        MockHttpServletRequest nullUri = new MockHttpServletRequest();
        nullUri.setRequestURI(null);
        assertTrue(filter.shouldNotFilter(nullUri));

        MockHttpServletRequest apiReq = new MockHttpServletRequest("GET", "/api/rules/show");
        assertTrue(filter.shouldNotFilter(apiReq));

        MockHttpServletRequest directFilterReq = new MockHttpServletRequest("GET", "/actuator/health");
        directFilterReq.setRemoteAddr("127.0.0.1");
        assertFalse(filter.shouldNotFilter(directFilterReq));
        MockHttpServletResponse okResp = new MockHttpServletResponse();
        filter.doFilter(directFilterReq, okResp, new MockFilterChain());
        assertEquals(200, okResp.getStatus());

        MockHttpServletRequest blockedFilterReq = new MockHttpServletRequest("GET", "/actuator/health");
        blockedFilterReq.setRemoteAddr("127.0.0.1");
        blockedFilterReq.addHeader("X-Real-IP", "198.51.100.7");
        MockHttpServletResponse forbiddenResp = new MockHttpServletResponse();
        filter.doFilter(blockedFilterReq, forbiddenResp, new MockFilterChain());
        assertEquals(403, forbiddenResp.getStatus());
    }
}
