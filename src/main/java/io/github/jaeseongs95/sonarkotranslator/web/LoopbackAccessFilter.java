package io.github.jaeseongs95.sonarkotranslator.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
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

    private static final List<String> FORWARDING_HEADERS = List.of(
            "Forwarded",
            "X-Forwarded-For",
            "X-Real-IP",
            "X-Forwarded-Host",
            "X-Forwarded-Proto",
            "Via"
    );

    @Bean
    public static WebServerFactoryCustomizer<TomcatServletWebServerFactory> loopbackGuardValveCustomizer() {
        return factory -> factory.addEngineValves(new ValveBase(true) {
            @Override
            public void invoke(Request request, Response response) throws IOException, ServletException {
                String uri = request.getRequestURI();
                if (uri != null && isProtectedPath(uri) && !isDirectLoopback(request)) {
                    writeForbiddenJson(response);
                    return;
                }
                getNext().invoke(request, response);
            }
        });
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri == null || !isProtectedPath(uri);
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
        if (request == null) {
            return false;
        }
        String remote = request.getRemoteAddr();
        if (!"127.0.0.1".equals(remote) && !"::1".equals(remote) && !"0:0:0:0:0:0:0:1".equals(remote)) {
            return false;
        }
        for (String header : FORWARDING_HEADERS) {
            if (request.getHeader(header) != null) {
                return false;
            }
        }
        return true;
    }

    static boolean isProtectedPath(String path) {
        return "/_l10n".equals(path)
                || path.startsWith("/_l10n/")
                || "/actuator".equals(path)
                || path.startsWith("/actuator/");
    }
}
