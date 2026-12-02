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
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.filter.ForwardedHeaderFilter;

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

        for (String header : List.of(
                "Forwarded",
                "X-Forwarded-For",
                "X-Real-IP",
                "X-Forwarded-Host",
                "X-Forwarded-Proto",
                "X-Forwarded-Port",
                "X-Forwarded-Prefix",
                "Via",
                "True-Client-IP",
                "CF-Connecting-IP"
        )) {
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

    @Test
    void normalizesEncodedMatrixDotBackslashAndCaseVariants() throws Exception {
        assertEquals("", LoopbackAccessFilter.normalizePath(null));
        assertEquals("", LoopbackAccessFilter.normalizePath(""));
        assertFalse(LoopbackAccessFilter.isProtectedPath(null));
        assertFalse(LoopbackAccessFilter.isProtectedPath(""));
        assertFalse(LoopbackAccessFilter.isProtectedRequest(null));

        assertEquals("/_l10n/reload", LoopbackAccessFilter.normalizePath("/_l10n;a=1/reload?x=1#frag"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/actuator;a=1/health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/%61ctuator/health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/%2561ctuator/health"));
        assertEquals("/_l10n/reload", LoopbackAccessFilter.normalizePath("/%5fl10n/reload"));
        assertEquals("/_l10n/reload", LoopbackAccessFilter.normalizePath("/%5Fl10n/reload"));
        assertEquals("/_l10n/reload", LoopbackAccessFilter.normalizePath("/_l10n%3ba=1/reload"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/foo/../actuator/health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/foo/..;a=1/actuator/health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/actuator;a=%5c../health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/actuator;a=%252f../health"));
        assertEquals("/_l10n/reload", LoopbackAccessFilter.normalizePath("/_l10n;a=%252f../reload"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/actuator;a=\\../health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/actuator;a=%2f../health"));
        assertEquals("/_l10n/reload", LoopbackAccessFilter.normalizePath("/_l10n%3ba=%252f../reload"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/%61ctuator;a=%252f../health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/foo/..;a=%252f/actuator/health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/./actuator/health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/../actuator/health"));
        assertEquals("/_l10n/reload", LoopbackAccessFilter.normalizePath("\\_l10n\\reload"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/ACTUATOR/health"));
        assertEquals("/actuator/health", LoopbackAccessFilter.normalizePath("/%252561ctuator/health"));
        assertEquals("/_l10n", LoopbackAccessFilter.normalizePath("/_l10n#frag"));
        assertEquals("/%", LoopbackAccessFilter.normalizePath("/%"));
        assertEquals("/%6z/api", LoopbackAccessFilter.normalizePath("/%6Z/api"));
        assertEquals("/%zz/api/rules", LoopbackAccessFilter.normalizePath("/%ZZ/api/rules"));

        MockHttpServletRequest servletSplitReq = new MockHttpServletRequest("GET", "/");
        servletSplitReq.setServletPath("/actuator");
        servletSplitReq.setPathInfo("/health");
        assertTrue(LoopbackAccessFilter.isProtectedRequest(servletSplitReq));

        for (String protectedVariant : List.of(
                "/_l10n;a=1/reload",
                "/actuator;a=1/health",
                "/_l10n;v=1",
                "/actuator;v=1",
                "/actuator;a=%5c../health",
                "/actuator;a=%252f../health",
                "/_l10n;a=%252f../reload",
                "/actuator;a=\\../health",
                "/actuator;a=%2f../health",
                "/_l10n%3ba=%252f../reload",
                "/%61ctuator;a=%252f../health",
                "/foo/..;a=%252f/actuator/health",
                "/%61ctuator/health",
                "/%5fl10n/reload",
                "/%5Fl10n/reload",
                "/%2561ctuator/health",
                "/_l10n%3ba=1/reload",
                "/foo/../actuator/health",
                "/foo/..;a=1/actuator/health",
                "/./actuator/health",
                "/../actuator/health",
                "\\_l10n\\reload",
                "/ACTUATOR/health"
        )) {
            assertTrue(LoopbackAccessFilter.isProtectedPath(protectedVariant),
                    "Expected protected path: " + protectedVariant);
        }

        LoopbackAccessFilter matrixFilter = new LoopbackAccessFilter();
        for (String bypassCandidate : List.of(
                "/actuator;a=%5c../health",
                "/actuator;a=%252f../health",
                "/_l10n;a=%252f../reload"
        )) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", bypassCandidate);
            req.setServletPath("");
            req.setRemoteAddr("127.0.0.1");
            req.addHeader("X-Forwarded-For", "127.0.0.1");
            assertFalse(matrixFilter.shouldNotFilter(req), "Filter must protect: " + bypassCandidate);
            MockHttpServletResponse resp = new MockHttpServletResponse();
            matrixFilter.doFilter(req, resp, new MockFilterChain());
            assertEquals(403, resp.getStatus(), "Filter must block spoofed request: " + bypassCandidate);
        }

        assertFalse(LoopbackAccessFilter.isProtectedPath("/api/rules/show"));
        assertFalse(LoopbackAccessFilter.isProtectedPath("/api/l10n/index"));
        assertFalse(LoopbackAccessFilter.isProtectedPath("/%ZZ/api/rules"));
        assertFalse(LoopbackAccessFilter.isProtectedPath("/actuators/health"));
    }

    @Test
    void rejectsSpoofedRequestsAcrossForwardedHeaderFilterAndWrappers() throws Exception {
        L10nCacheReader cacheReader = mock(L10nCacheReader.class);
        L10nCacheReloader cacheReloader = mock(L10nCacheReloader.class);
        L10nAdminController controller = new L10nAdminController(cacheReader, cacheReloader);
        LoopbackAccessFilter loopbackFilter = new LoopbackAccessFilter();
        ForwardedHeaderFilter forwardedFilter = new ForwardedHeaderFilter(false);

        // Non-loopback caller with Forwarded: for=127.0.0.1 stripped by ForwardedHeaderFilter
        MockHttpServletRequest spoofedExternal = new MockHttpServletRequest("GET", "/actuator/health");
        spoofedExternal.setRemoteAddr("203.0.113.10");
        spoofedExternal.addHeader("Forwarded", "for=127.0.0.1");
        MockHttpServletResponse resp1 = new MockHttpServletResponse();
        forwardedFilter.doFilter(spoofedExternal, resp1, (req, res) ->
                loopbackFilter.doFilter(req, res, new MockFilterChain()));
        assertEquals(403, resp1.getStatus());

        // Loopback socket caller with matrix path & X-Forwarded-For stripped by ForwardedHeaderFilter
        MockHttpServletRequest spoofedMatrix = new MockHttpServletRequest("GET", "/actuator;a=1/health");
        spoofedMatrix.setRemoteAddr("127.0.0.1");
        spoofedMatrix.addHeader("X-Forwarded-For", "127.0.0.1");
        MockHttpServletResponse resp2 = new MockHttpServletResponse();
        forwardedFilter.doFilter(spoofedMatrix, resp2, (req, res) ->
                loopbackFilter.doFilter(req, res, new MockFilterChain()));
        assertEquals(403, resp2.getStatus());

        // Wrapper hiding X-Forwarded-For cannot bypass isDirectLoopback or controller check
        MockHttpServletRequest spoofedReload = new MockHttpServletRequest("POST", "/_l10n;a=1/reload");
        spoofedReload.setRemoteAddr("127.0.0.1");
        spoofedReload.addHeader("X-Forwarded-For", "127.0.0.1");
        HttpServletRequestWrapper strippedWrapper = new HttpServletRequestWrapper(spoofedReload) {
            @Override
            public String getHeader(String name) {
                return null;
            }
        };
        assertFalse(LoopbackAccessFilter.isDirectLoopback(strippedWrapper));
        assertTrue(LoopbackAccessFilter.isProtectedRequest(strippedWrapper));
        assertEquals(HttpStatus.FORBIDDEN, controller.reload(strippedWrapper).getStatusCode());

        // Valve DIRECT_LOOPBACK_ATTR=false alone forces denial even if headers were cleared
        MockHttpServletRequest valveTagged = new MockHttpServletRequest("POST", "/_l10n/reload");
        valveTagged.setRemoteAddr("127.0.0.1");
        valveTagged.setAttribute(LoopbackAccessFilter.DIRECT_LOOPBACK_ATTR, Boolean.FALSE);
        assertFalse(LoopbackAccessFilter.isDirectLoopback(valveTagged));
        assertEquals(HttpStatus.FORBIDDEN, controller.reload(valveTagged).getStatusCode());
    }
}
