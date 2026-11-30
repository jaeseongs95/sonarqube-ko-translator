package io.github.jaeseongs95.sonarkotranslator.config;

import io.github.jaeseongs95.sonarkotranslator.transform.ResponseTransformService;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

import static org.springframework.cloud.gateway.server.mvc.filter.AfterFilterFunctions.modifyResponseBody;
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
                .before(removeRequestParameter("ts"))
                .after(modifyResponseBody(
                        String.class,
                        String.class,
                        MediaType.APPLICATION_JSON_VALUE,
                        transformService::transform
                ))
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
                .after(modifyResponseBody(
                        String.class,
                        String.class,
                        MediaType.APPLICATION_JSON_VALUE,
                        transformService::transform
                ))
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
}
