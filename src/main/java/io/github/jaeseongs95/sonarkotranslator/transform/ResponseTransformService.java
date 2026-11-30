package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.L10nCacheReader;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ResponseTransformService {

    private static final Logger log = LoggerFactory.getLogger(ResponseTransformService.class);

    private final L10nCacheReader cacheReader;
    private final ObjectMapper objectMapper;
    private final List<ApiPayloadTransformer> transformers;

    public ResponseTransformService(
            L10nCacheReader cacheReader,
            ObjectMapper objectMapper,
            List<ApiPayloadTransformer> transformers
    ) {
        this.cacheReader = cacheReader;
        this.objectMapper = objectMapper;
        this.transformers = List.copyOf(transformers);
    }

    public String[] supportedRoutePaths() {
        return transformers.stream()
                .filter(ApiPayloadTransformer::requiresAcceptLanguageHeader)
                .flatMap(t -> t.routePaths().stream())
                .distinct()
                .toArray(String[]::new);
    }

    public String[] localeParamRoutePaths() {
        return transformers.stream()
                .filter(t -> !t.requiresAcceptLanguageHeader())
                .flatMap(t -> t.routePaths().stream())
                .distinct()
                .toArray(String[]::new);
    }

    public String transform(ServerRequest request, ServerResponse _response, String body) {
        return transform(request, body);
    }

    public String transform(ServerRequest request, String body) {
        if (body == null || body.isBlank()) {
            return body;
        }
        String path = request.path();
        CacheSnapshot snap = cacheReader.snapshot();
        if (snap.isEmpty()) {
            return body;
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            boolean changed = transformNode(path, root, snap);
            return changed ? objectMapper.writeValueAsString(root) : body;
        } catch (Exception e) {
            log.warn("Fail-open on response transform for {}: {}", path, e.getMessage());
            return body;
        }
    }

    public boolean transformNode(String path, JsonNode root, CacheSnapshot snap) {
        for (ApiPayloadTransformer transformer : transformers) {
            if (transformer.supports(path)) {
                return transformer.transform(root, snap);
            }
        }
        return false;
    }
}
