package io.github.jaeseongs95.sonarkotranslator.transform;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Component
public class DashboardsPayloadTransformer implements ApiPayloadTransformer {

    private static final Logger log = LoggerFactory.getLogger(DashboardsPayloadTransformer.class);

    private final ObjectMapper objectMapper;

    public DashboardsPayloadTransformer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public List<String> routePaths() {
        return List.of("/api/v2/dashboards", "/api/v2/dashboards/**");
    }

    @Override
    public boolean supports(String path) {
        return path != null && path.startsWith("/api/v2/dashboards");
    }

    @Override
    public boolean transform(JsonNode root, CacheSnapshot snap) {
        boolean changed = false;
        if (root instanceof ObjectNode obj) {
            if (obj.has("key")) {
                changed |= translateDashboardObject(obj, snap);
            }
            for (String listKey : List.of("dashboards", "builtInDashboards", "items")) {
                if (obj.get(listKey) instanceof ArrayNode arr) {
                    changed |= translateArray(arr, snap);
                }
            }
        } else if (root instanceof ArrayNode arr) {
            changed = translateArray(arr, snap);
        }
        return changed;
    }

    private boolean translateArray(ArrayNode arr, CacheSnapshot snap) {
        boolean changed = false;
        for (JsonNode n : arr) {
            if (n instanceof ObjectNode d) {
                changed |= translateDashboardObject(d, snap);
            }
        }
        return changed;
    }

    private boolean translateDashboardObject(ObjectNode d, CacheSnapshot snap) {
        String dkey = d.path("key").asString(null);
        if (dkey == null) {
            return false;
        }
        boolean changed = applyKeyTranslation(d, "name", "dashboard." + dkey + ".name", snap);
        changed |= applyKeyTranslation(d, "description", "dashboard." + dkey + ".description", snap);

        JsonNode layoutNode = d.get("layout");
        if (layoutNode != null && layoutNode.isString()) {
            try {
                JsonNode layout = objectMapper.readTree(layoutNode.asString());
                if (layout instanceof ObjectNode layoutObj && layoutObj.get("children") instanceof ArrayNode children) {
                    boolean layoutChanged = false;
                    for (JsonNode ch : children) {
                        if (ch instanceof ObjectNode chObj) {
                            String ck = chObj.path("key").asString("");
                            if (ck.isEmpty()) {
                                continue;
                            }
                            layoutChanged |= applyKeyTranslation(chObj, "name", "dashboard." + dkey + ".section." + ck + ".name", snap);
                            layoutChanged |= applyKeyTranslation(chObj, "description", "dashboard." + dkey + ".section." + ck + ".description", snap);
                        }
                    }
                    if (layoutChanged) {
                        d.put("layout", objectMapper.writeValueAsString(layoutObj));
                        changed = true;
                    }
                }
            } catch (Exception e) {
                log.debug("Skipping layout JSON parse for dashboard {}: {}", dkey, e.getMessage());
            }
        }
        return changed;
    }

    private static boolean applyKeyTranslation(ObjectNode node, String field, String dashKey, CacheSnapshot snap) {
        String ko = snap.dashboards().get(dashKey);
        if (ko != null) {
            node.put(field, ko);
            return true;
        }
        return false;
    }
}
