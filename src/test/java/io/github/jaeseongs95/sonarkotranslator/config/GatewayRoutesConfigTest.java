package io.github.jaeseongs95.sonarkotranslator.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.L10nCacheReader;
import io.github.jaeseongs95.sonarkotranslator.transform.L10nIndexPayloadTransformer;
import io.github.jaeseongs95.sonarkotranslator.transform.ResponseTransformService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.server.mvc.common.MvcUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.ObjectMapper;

class GatewayRoutesConfigTest {

    private final ResponseTransformService transformService = createTransformService();

    @Test
    void isJsonContentTypeRecognizesJsonAndProblemJsonOnly() {
        assertThat(GatewayRoutesConfig.isJsonContentType(null)).isFalse();
        assertThat(GatewayRoutesConfig.isJsonContentType(MediaType.TEXT_PLAIN)).isFalse();
        assertThat(GatewayRoutesConfig.isJsonContentType(MediaType.APPLICATION_OCTET_STREAM)).isFalse();
        assertThat(GatewayRoutesConfig.isJsonContentType(new MediaType("text", "json"))).isFalse();
        assertThat(GatewayRoutesConfig.isJsonContentType(MediaType.APPLICATION_JSON)).isTrue();
        assertThat(GatewayRoutesConfig.isJsonContentType(MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
        assertThat(GatewayRoutesConfig.isJsonContentType(
                new MediaType("application", "problem+json", StandardCharsets.ISO_8859_1))).isTrue();
    }

    @Test
    void transformJsonResponseHandlesStatusContentTypeSizeLimitsAndStreamErrors() throws Exception {
        BiFunction<ServerRequest, ServerResponse, ServerResponse> filter =
                GatewayRoutesConfig.transformJsonResponse(transformService, 64L);

        // Non-2xx status passes through untouched
        ServerRequest req404 = mockRequest("/api/l10n/index");
        ServerResponse resp404 = mutableResponse(HttpStatus.NOT_FOUND, h -> {});
        assertThat(filter.apply(req404, resp404)).isSameAs(resp404);

        // Non-JSON content type passes through untouched
        ServerRequest reqText = mockRequest("/api/l10n/index");
        ServerResponse respText = mutableResponse(HttpStatus.OK, h -> h.setContentType(MediaType.TEXT_PLAIN));
        assertThat(filter.apply(reqText, respText)).isSameAs(respText);

        // Content-Length exceeding limit skips reading upstream stream
        ServerRequest reqTooBigHeader = mockRequest("/api/l10n/index");
        byte[] origBytes = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        reqTooBigHeader.attributes().put(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR, new ByteArrayInputStream(origBytes));
        ServerResponse respTooBigHeader = mutableResponse(HttpStatus.OK, h -> {
            h.setContentType(MediaType.APPLICATION_JSON);
            h.setContentLength(100L);
        });
        assertThat(filter.apply(reqTooBigHeader, respTooBigHeader)).isSameAs(respTooBigHeader);
        assertThat(((InputStream) reqTooBigHeader.attributes().get(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR))
                .readAllBytes()).isEqualTo(origBytes);

        // Non-InputStream attribute returns response without failure
        ServerRequest reqNoStream = mockRequest("/api/l10n/index");
        reqNoStream.attributes().put(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR, "not-a-stream");
        ServerResponse respNoStream = mutableResponse(HttpStatus.OK, h -> h.setContentType(MediaType.APPLICATION_JSON));
        assertThat(filter.apply(reqNoStream, respNoStream)).isSameAs(respNoStream);

        // Streaming response exceeding limit (without Content-Length) reassembles SequenceInputStream intact
        byte[] oversizeBody = ("{\"effectiveLocale\":\"en\",\"messages\":{\"pad\":\"" + "x".repeat(80) + "\"}}")
                .getBytes(StandardCharsets.UTF_8);
        ServerRequest reqStreamOver = mockRequest("/api/l10n/index");
        reqStreamOver.attributes().put(
                MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR,
                new ByteArrayInputStream(oversizeBody)
        );
        ServerResponse respStreamOver = mutableResponse(HttpStatus.OK, h -> {
            h.setContentType(MediaType.APPLICATION_JSON);
            h.setETag("\"keep-me\"");
        });
        filter.apply(reqStreamOver, respStreamOver);
        InputStream restored = (InputStream) reqStreamOver.attributes().get(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR);
        assertThat(restored.readAllBytes()).isEqualTo(oversizeBody);
        assertThat(respStreamOver.headers().getETag()).isEqualTo("\"keep-me\"");

        // Unchanged body preserves ETag and original bytes
        byte[] unchangedBody = "{\"untouched\":true}".getBytes(StandardCharsets.UTF_8);
        ServerRequest reqUnchanged = mockRequest("/api/l10n/index");
        reqUnchanged.attributes().put(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR, new ByteArrayInputStream(unchangedBody));
        ServerResponse respUnchanged = mutableResponse(HttpStatus.OK, h -> {
            h.setContentType(MediaType.APPLICATION_JSON);
            h.setETag("\"same\"");
        });
        filter.apply(reqUnchanged, respUnchanged);
        assertThat(respUnchanged.headers().getETag()).isEqualTo("\"same\"");
        assertThat(((InputStream) reqUnchanged.attributes().get(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR))
                .readAllBytes()).isEqualTo(unchangedBody);

        // Changed body removes ETag and Content-Length and honors explicit charset
        byte[] changedBody = "{\"effectiveLocale\":\"en\",\"messages\":{\"k\":\"v\"}}"
                .getBytes(StandardCharsets.UTF_8);
        ServerRequest reqChanged = mockRequest("/api/l10n/index");
        reqChanged.attributes().put(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR, new ByteArrayInputStream(changedBody));
        ServerResponse respChanged = mutableResponse(HttpStatus.OK, h -> {
            h.setContentType(new MediaType("application", "json", StandardCharsets.UTF_8));
            h.setContentLength(changedBody.length);
            h.setETag("\"stale\"");
        });
        filter.apply(reqChanged, respChanged);
        assertThat(respChanged.headers().containsHeader(HttpHeaders.ETAG)).isFalse();
        assertThat(respChanged.headers().containsHeader(HttpHeaders.CONTENT_LENGTH)).isFalse();
        String outJson = new String(
                ((InputStream) reqChanged.attributes().get(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR)).readAllBytes(),
                StandardCharsets.UTF_8
        );
        assertThat(outJson).contains("번역값");

        // IOException from upstream stream throws UncheckedIOException
        ServerRequest reqBroken = mockRequest("/api/l10n/index");
        reqBroken.attributes().put(MvcUtils.CLIENT_RESPONSE_INPUT_STREAM_ATTR, new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("boom");
            }
        });
        ServerResponse respBroken = mutableResponse(HttpStatus.OK, h -> h.setContentType(MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> filter.apply(reqBroken, respBroken))
                .isInstanceOf(UncheckedIOException.class);
    }

    private static ServerResponse mutableResponse(HttpStatusCode status, Consumer<HttpHeaders> headerConfig) {
        HttpHeaders headers = new HttpHeaders();
        headerConfig.accept(headers);
        MultiValueMap<String, Cookie> cookies = new LinkedMultiValueMap<>();
        return new ServerResponse() {
            @Override
            public HttpStatusCode statusCode() {
                return status;
            }

            @Override
            public HttpHeaders headers() {
                return headers;
            }

            @Override
            public MultiValueMap<String, Cookie> cookies() {
                return cookies;
            }

            @Override
            public ModelAndView writeTo(HttpServletRequest request, HttpServletResponse response, Context context) {
                return null;
            }
        };
    }

    private static ServerRequest mockRequest(String path) {
        MockHttpServletRequest servletReq = new MockHttpServletRequest("GET", path);
        return ServerRequest.create(servletReq, List.of(new JacksonJsonHttpMessageConverter()));
    }

    private static ResponseTransformService createTransformService() {
        ObjectMapper mapper = new ObjectMapper();
        CacheSnapshot snap = new CacheSnapshot(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of("k", "번역값"),
                Map.of(),
                Map.of(),
                OffsetDateTime.now()
        );
        L10nCacheReader cacheReader = () -> snap;
        return new ResponseTransformService(
                cacheReader,
                mapper,
                List.of(new L10nIndexPayloadTransformer())
        );
    }
}
