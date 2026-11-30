package io.github.jaeseongs95.sonarkotranslator.config;

import io.github.jaeseongs95.sonarkotranslator.service.ResponseTransformService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.RequestPredicates;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

import static org.springframework.cloud.gateway.server.mvc.filter.AfterFilterFunctions.modifyResponseBody;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.removeRequestHeader;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;
import static org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.header;
import static org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.method;
import static org.springframework.cloud.gateway.server.mvc.predicate.GatewayRequestPredicates.path;

@Configuration
public class GatewayRoutesConfig {

    @Bean
    public RouterFunction<ServerResponse> koTransformRoute(
            L10nAppProperties props,
            ResponseTransformService transformService
    ) {
        return route("ko-l10n-transform")
                .route(
                        method(HttpMethod.GET)
                                .and(path(
                                        "/api/rules/show",
                                        "/api/rules/search",
                                        "/api/issues/search",
                                        "/api/hotspots/show",
                                        "/api/v2/dashboards",
                                        "/api/v2/dashboards/**"
                                ))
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
