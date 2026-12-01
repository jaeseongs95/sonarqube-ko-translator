package io.github.jaeseongs95.sonarkotranslator.config;

import io.github.jaeseongs95.sonarkotranslator.transform.ResponseTransformService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.removeRequestHeader;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.removeRequestParameter;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;
import static org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.header;
import static org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.method;
import static org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.path;

@Configuration
public class GatewayRoutesConfig {

    private static final Pattern KO_LOCALE_PARAM = Pattern.compile("(?i)^ko([_-].*)?$");

    @Bean
    public RouterFunction<ServerResponse> koL10nIndexRoute(
            L10nAppProperties props,
            ResponseTransformService transformService
    ) {
        return route("ko-l10n-index")
                .route(
                        method(HttpMethod.GET)
                                .and(path(transformService.localeParamRoutePaths()))
                                .and(RequestPredicates.param("locale",
                                        locale -> locale != null && KO_LOCALE_PARAM.matcher(locale).matches())),
                        http()
                )
                .before(uri(props.getUpstreamUrl()))
                .before(removeRequestHeader("Accept-Encoding"))
                .before(removeRequestHeader("If-None-Match"))
                .before(removeRequestHeader("If-Modified-Since"))
                .before(removeRequestParameter("ts"))
                .after(transformJsonResponse(transformService, props.getMaxTransformBytes()))
                .build();
    }

    @Bean
    public RouterFunction<ServerResponse> koTransformRoute(
            L10nAppProperties props,
            ResponseTransformService transformService
    ) {
        return route("ko-l10n-transform")
                .route(
                        method(HttpMethod.GET)
                                .and(path(transformService.supportedRoutePaths()))
                                .and(header("Accept-Language", "(?i).*ko.*")),
                        http()
                )
                .before(uri(props.getUpstreamUrl()))
                .before(removeRequestHeader("Accept-Encoding"))
                .after(transformJsonResponse(transformService, props.getMaxTransformBytes()))
                .build();
    }

    @Bean
    public RouterFunction<ServerResponse> passthroughRoute(L10nAppProperties props) {
        return route("sonarqube-passthrough")
                .route(
                        RequestPredicates.path("/_l10n/**").negate()
                                .and(RequestPredicates.path("/actuator/**").negate())
                                .and(path("/**")),
                        http()
                )
                .before(uri(props.getUpstreamUrl()))
                .build();
    }

    static BiFunction<ServerRequest, ServerResponse, ServerResponse> transformJsonResponse(
            ResponseTransformService transformService,
            long maxTransformBytes
    ) {
        int limit = (int) Math.min(Math.max(0L, maxTransformBytes), Integer.MAX_VALUE - 8L);
        return (request, response) -> {
            if (!response.statusCode().is2xxSuccessful()) {
                return response;
            }
            MediaType contentType = response.headers().getContentType();
            if (!isJsonContentType(contentType)) {
                return response;
            }
            if (response.headers().getContentLength() > limit) {
                return response;
            }
            Object streamAttr = request.attributes().get(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR);
            if (!(streamAttr instanceof InputStream upstreamStream)) {
                return response;
            }
            try {
                byte[] prefix = readAtMost(upstreamStream, limit + 1);
                if (prefix.length > limit) {
                    request.attributes().put(
                            MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR,
                            new SequenceInputStream(new ByteArrayInputStream(prefix), upstreamStream)
                    );
                    return response;
                }
                upstreamStream.close();
                Charset charset = contentType.getCharset() != null ? contentType.getCharset() : StandardCharsets.UTF_8;
                String body = new String(prefix, charset);
                String rewritten = transformService.transform(request, body);
                boolean changed = !rewritten.equals(body);
                byte[] outBytes = changed ? rewritten.getBytes(charset) : prefix;
                request.attributes().put(
                        MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR,
                        new ByteArrayInputStream(outBytes)
                );
                response.headers().remove(HttpHeaders.CONTENT_LENGTH);
                if (changed) {
                    response.headers().remove(HttpHeaders.ETAG);
                }
                return response;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
    }

    static boolean isJsonContentType(MediaType contentType) {
        if (contentType == null) {
            return false;
        }
        String type = contentType.getType().toLowerCase(Locale.ROOT);
        String subtype = contentType.getSubtype().toLowerCase(Locale.ROOT);
        return "application".equals(type) && ("json".equals(subtype) || subtype.endsWith("+json"));
    }

    private static byte[] readAtMost(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(4096, maxBytes));
        byte[] buffer = new byte[Math.min(8192, maxBytes)];
        int remaining = maxBytes;
        while (remaining > 0) {
            int n = in.read(buffer, 0, Math.min(buffer.length, remaining));
            if (n == -1) {
                break;
            }
            out.write(buffer, 0, n);
            remaining -= n;
        }
        return out.toByteArray();
    }
}
