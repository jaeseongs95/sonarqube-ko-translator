package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import java.util.List;
import tools.jackson.databind.JsonNode;

public interface ApiPayloadTransformer {

    List<String> routePaths();

    default boolean requiresAcceptLanguageHeader() {
        return true;
    }

    boolean supports(String path);

    boolean transform(JsonNode root, CacheSnapshot snap);
}
