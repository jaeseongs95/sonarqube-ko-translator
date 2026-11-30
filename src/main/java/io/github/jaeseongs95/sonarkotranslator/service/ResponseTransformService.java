package io.github.jaeseongs95.sonarkotranslator.service;

import io.github.jaeseongs95.sonarkotranslator.service.L10nCacheService.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.service.L10nCacheService.SectionKey;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

@Service
public class ResponseTransformService {

    private static final Logger log = LoggerFactory.getLogger(ResponseTransformService.class);

    private final L10nCacheService cacheService;
    private final ObjectMapper objectMapper;

    public ResponseTransformService(L10nCacheService cacheService, ObjectMapper objectMapper) {
        this.cacheService = cacheService;
        this.objectMapper = objectMapper;
    }

    public String transform(ServerRequest request, ServerResponse _response, String body) {
        return transform(request, body);
    }

    public String transform(ServerRequest request, String body) {
        if (body == null || body.isBlank()) {
            return body;
        }
        String path = request.path();
        CacheSnapshot snap = cacheService.snapshot();
        if (snap.ruleNames().isEmpty() && snap.ruleSections().isEmpty() && snap.dashboards().isEmpty()) {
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
        if ("/api/rules/show".equals(path) && root instanceof ObjectNode obj) {
            if (obj.get("rule") instanceof ObjectNode ruleObj) {
                return translateRule(ruleObj, snap);
            }
        } else if ("/api/rules/search".equals(path) && root instanceof ObjectNode obj) {
            if (obj.get("rules") instanceof ArrayNode rules) {
                boolean changed = false;
                for (JsonNode n : rules) {
                    if (n instanceof ObjectNode ruleObj && translateRule(ruleObj, snap)) {
                        changed = true;
                    }
                }
                return changed;
            }
        } else if ("/api/issues/search".equals(path) && root instanceof ObjectNode obj) {
            if (obj.get("rules") instanceof ArrayNode rules) {
                boolean changed = false;
                for (JsonNode n : rules) {
                    if (n instanceof ObjectNode ruleObj) {
                        String key = ruleObj.path("key").asString(null);
                        if (key != null && snap.ruleNames().containsKey(key)) {
                            ruleObj.put("name", snap.ruleNames().get(key));
                            changed = true;
                        }
                    }
                }
                return changed;
            }
        } else if ("/api/hotspots/show".equals(path) && root instanceof ObjectNode obj) {
            if (obj.get("rule") instanceof ObjectNode ruleObj) {
                return translateHotspotRule(ruleObj, snap);
            }
        } else if (path != null && path.startsWith("/api/v2/dashboards")) {
            return translateDashboardsPayload(root, snap);
        }
        return false;
    }

    private boolean translateRule(ObjectNode rule, CacheSnapshot snap) {
        String rk = rule.path("key").asString(null);
        if (rk == null) {
            return false;
        }
        boolean changed = false;
        String koName = snap.ruleNames().get(rk);
        if (koName != null) {
            rule.put("name", koName);
            changed = true;
        }
        if (rule.has("htmlDesc")) {
            String koDesc = snap.ruleSections().get(new SectionKey(rk, "default", ""));
            if (koDesc != null) {
                rule.put("htmlDesc", koDesc);
                changed = true;
            }
        }
        if (rule.get("descriptionSections") instanceof ArrayNode sections) {
            for (JsonNode secNode : sections) {
                if (secNode instanceof ObjectNode secObj) {
                    String skey = secObj.path("key").asString("");
                    String ctx = secObj.path("context").path("key").asString("");
                    String ko = snap.ruleSections().get(new SectionKey(rk, skey, ctx));
                    if (ko == null && !ctx.isEmpty()) {
                        ko = snap.ruleSections().get(new SectionKey(rk, skey, ""));
                    }
                    if (ko != null) {
                        secObj.put("content", ko);
                        changed = true;
                    }
                }
            }
        }
        return changed;
    }

    private boolean translateHotspotRule(ObjectNode rule, CacheSnapshot snap) {
        String rk = rule.path("key").asString(null);
        if (rk == null) {
            return false;
        }
        boolean changed = false;
        String koName = snap.ruleNames().get(rk);
        if (koName != null) {
            rule.put("name", koName);
            changed = true;
        }
        Map<String, String> fieldToSection = Map.of(
                "riskDescription", "root_cause",
                "vulnerabilityDescription", "assess_the_problem",
                "fixRecommendations", "how_to_fix"
        );
        for (Map.Entry<String, String> entry : fieldToSection.entrySet()) {
            if (rule.has(entry.getKey())) {
                String ko = snap.ruleSections().get(new SectionKey(rk, entry.getValue(), ""));
                if (ko != null) {
                    rule.put(entry.getKey(), ko);
                    changed = true;
                }
            }
        }
        return changed;
    }

    private boolean translateDashboardsPayload(JsonNode root, CacheSnapshot snap) {
        boolean changed = false;
        if (root instanceof ObjectNode obj) {
            if (obj.has("key")) {
                changed |= translateDashboardObject(obj, snap);
            }
            for (String listKey : List.of("dashboards", "builtInDashboards", "items")) {
                if (obj.get(listKey) instanceof ArrayNode arr) {
                    for (JsonNode n : arr) {
                        if (n instanceof ObjectNode d) {
                            changed |= translateDashboardObject(d, snap);
                        }
                    }
                }
            }
        } else if (root instanceof ArrayNode arr) {
            for (JsonNode n : arr) {
                if (n instanceof ObjectNode d) {
                    changed |= translateDashboardObject(d, snap);
                }
            }
        }
        return changed;
    }

    private boolean translateDashboardObject(ObjectNode d, CacheSnapshot snap) {
        String dkey = d.path("key").asString(null);
        if (dkey == null) {
            return false;
        }
        boolean changed = false;
        String kName = "dashboard." + dkey + ".name";
        if (snap.dashboards().containsKey(kName)) {
            d.put("name", snap.dashboards().get(kName));
            changed = true;
        }
        String kDesc = "dashboard." + dkey + ".description";
        if (snap.dashboards().containsKey(kDesc)) {
            d.put("description", snap.dashboards().get(kDesc));
            changed = true;
        }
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
                            String kn = "dashboard." + dkey + ".section." + ck + ".name";
                            if (snap.dashboards().containsKey(kn)) {
                                chObj.put("name", snap.dashboards().get(kn));
                                layoutChanged = true;
                            }
                            String kd = "dashboard." + dkey + ".section." + ck + ".description";
                            if (snap.dashboards().containsKey(kd)) {
                                chObj.put("description", snap.dashboards().get(kd));
                                layoutChanged = true;
                            }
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
}
