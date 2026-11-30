package io.github.jaeseongs95.sonarkotranslator.web;

import io.github.jaeseongs95.sonarkotranslator.service.L10nCacheService;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class L10nAdminController {

    private final L10nCacheService cacheService;

    public L10nAdminController(L10nCacheService cacheService) {
        this.cacheService = cacheService;
    }

    @PostMapping("/_l10n/reload")
    public ResponseEntity<Map<String, Object>> reload(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (!"127.0.0.1".equals(remote) && !"::1".equals(remote) && !"0:0:0:0:0:0:0:1".equals(remote)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Forbidden"));
        }
        boolean reloaded = cacheService.reload(true);
        L10nCacheService.CacheSnapshot snap = cacheService.snapshot();
        return ResponseEntity.ok(Map.of(
                "reloaded", reloaded,
                "ruleNames", snap.ruleNames().size(),
                "ruleSections", snap.ruleSections().size(),
                "dashboards", snap.dashboards().size()
        ));
    }
}
