package io.github.jaeseongs95.sonarkotranslator.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import org.apache.catalina.connector.Request;
import org.apache.catalina.connector.Response;
import org.apache.catalina.valves.ValveBase;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Restricts administrative ({@code /_l10n/**}) and actuator ({@code /actuator/**}) endpoints
 * to direct loopback callers without reverse-proxy forwarding headers, both at Tomcat valve
 * level (prior to forwarded-header processing) and in the Servlet filter chain.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class LoopbackAccessFilter extends OncePerRequestFilter {

    static final String DIRECT_LOOPBACK_ATTR = LoopbackAccessFilter.class.getName() + ".DIRECT_LOOPBACK";

    private static final int MAX_DECODE_PASSES = 3;

    private static final List<String> FORWARDING_HEADERS = List.of(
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
    );

    @Bean
    public static WebServerFactoryCustomizer<TomcatServletWebServerFactory> loopbackGuardValveCustomizer() {
        return factory -> factory.addEngineValves(new ValveBase(true) {
            @Override
            public void invoke(Request request, Response response) throws IOException, ServletException {
                boolean directLoopback = isDirectLoopback(request);
                request.setAttribute(DIRECT_LOOPBACK_ATTR, directLoopback);
                if (isProtectedRequest(request) && !directLoopback) {
                    writeForbiddenJson(response);
                    return;
                }
                getNext().invoke(request, response);
            }
        });
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !isProtectedRequest(request);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!isDirectLoopback(request)) {
            writeForbiddenJson(response);
            return;
        }
        filterChain.doFilter(request, response);
    }

    static void writeForbiddenJson(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"Forbidden\"}");
    }

    public static boolean isDirectLoopback(HttpServletRequest request) {
        if (request == null || Boolean.FALSE.equals(request.getAttribute(DIRECT_LOOPBACK_ATTR))) {
            return false;
        }
        HttpServletRequest current = request;
        while (current != null) {
            if (!isLoopbackAddress(current.getRemoteAddr()) || hasForwardingHeader(current)) {
                return false;
            }
            current = unwrapRequest(current);
        }
        return true;
    }

    private static boolean isLoopbackAddress(String remote) {
        return "127.0.0.1".equals(remote)
                || "::1".equals(remote)
                || "0:0:0:0:0:0:0:1".equals(remote);
    }

    private static boolean hasForwardingHeader(HttpServletRequest request) {
        for (String header : FORWARDING_HEADERS) {
            if (request.getHeader(header) != null) {
                return true;
            }
        }
        return false;
    }

    private static HttpServletRequest unwrapRequest(HttpServletRequest request) {
        if (request instanceof HttpServletRequestWrapper wrapper) {
            ServletRequest inner = wrapper.getRequest();
            if (inner instanceof HttpServletRequest innerHttp && innerHttp != request) {
                return innerHttp;
            }
        }
        return null;
    }

    static boolean isProtectedRequest(HttpServletRequest request) {
        HttpServletRequest current = request;
        while (current != null) {
            if (hasProtectedUri(current)) {
                return true;
            }
            current = unwrapRequest(current);
        }
        return false;
    }

    private static boolean hasProtectedUri(HttpServletRequest request) {
        if (isProtectedPath(request.getRequestURI())
                || isProtectedPath(joinPaths(request.getServletPath(), request.getPathInfo()))) {
            return true;
        }
        if (request instanceof Request tomcatReq) {
            return isProtectedPath(tomcatReq.getDecodedRequestURI());
        }
        return false;
    }

    private static String joinPaths(String servletPath, String pathInfo) {
        String left = servletPath == null ? "" : servletPath;
        String right = pathInfo == null ? "" : pathInfo;
        return left + right;
    }

    static String normalizePath(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "";
        }
        String path = stripQueryAndFragment(rawPath);
        Deque<String> segments = new ArrayDeque<>();
        for (String rawSeg : path.split("/")) {
            String decoded = decodeSegment(stripMatrixParams(rawSeg));
            for (String sub : decoded.replace('\\', '/').split("/")) {
                if (sub.isEmpty() || ".".equals(sub)) {
                    continue;
                }
                if ("..".equals(sub)) {
                    if (!segments.isEmpty()) {
                        segments.removeLast();
                    }
                } else {
                    segments.addLast(sub);
                }
            }
        }
        return ("/" + String.join("/", segments)).toLowerCase(Locale.ROOT);
    }

    private static String stripMatrixParams(String segment) {
        int semi = segment.indexOf(';');
        return semi >= 0 ? segment.substring(0, semi) : segment;
    }

    private static String decodeSegment(String segment) {
        String current = segment;
        for (int pass = 0; pass < MAX_DECODE_PASSES; pass++) {
            String next = percentDecode(current);
            if (next.equals(current)) {
                break;
            }
            current = stripMatrixParams(next);
        }
        return current;
    }

    private static String stripQueryAndFragment(String rawPath) {
        int qIdx = rawPath.indexOf('?');
        int fIdx = rawPath.indexOf('#');
        int cut = rawPath.length();
        if (qIdx >= 0) {
            cut = Math.min(cut, qIdx);
        }
        if (fIdx >= 0) {
            cut = Math.min(cut, fIdx);
        }
        return rawPath.substring(0, cut);
    }

    private static String percentDecode(String input) {
        if (input.indexOf('%') < 0) {
            return input;
        }
        StringBuilder out = new StringBuilder(input.length());
        ByteArrayOutputStream hexBytes = new ByteArrayOutputStream();
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (c == '%' && i + 2 < input.length()) {
                int hi = Character.digit(input.charAt(i + 1), 16);
                int lo = Character.digit(input.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    hexBytes.write((hi << 4) | lo);
                    i += 3;
                    continue;
                }
            }
            flushDecodedBytes(hexBytes, out);
            out.append(c);
            i++;
        }
        flushDecodedBytes(hexBytes, out);
        return out.toString();
    }

    private static void flushDecodedBytes(ByteArrayOutputStream hexBytes, StringBuilder out) {
        if (hexBytes.size() > 0) {
            out.append(hexBytes.toString(StandardCharsets.UTF_8));
            hexBytes.reset();
        }
    }

    static boolean isProtectedPath(String path) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        String normalized = normalizePath(path);
        return "/_l10n".equals(normalized)
                || normalized.startsWith("/_l10n/")
                || "/actuator".equals(normalized)
                || normalized.startsWith("/actuator/");
    }
}
