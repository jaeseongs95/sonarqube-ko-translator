package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class L10nIndexPayloadTransformer implements ApiPayloadTransformer {

    @Override
    public List<String> routePaths() {
        return List.of("/api/l10n/index");
    }

    @Override
    public boolean requiresAcceptLanguageHeader() {
        return false;
    }

    @Override
    public boolean supports(String path) {
        return "/api/l10n/index".equals(path);
    }

    @Override
    public boolean transform(JsonNode root, CacheSnapshot snap) {
        if (snap.uiMessages().isEmpty()
                || !(root instanceof ObjectNode obj)
                || !(obj.get("messages") instanceof ObjectNode messagesObj)) {
            return false;
        }
        obj.put("effectiveLocale", "ko");
        snap.uiMessages().forEach(messagesObj::put);
        return true;
    }
}
