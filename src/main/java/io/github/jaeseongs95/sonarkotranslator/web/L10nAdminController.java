package io.github.jaeseongs95.sonarkotranslator.web;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.L10nCacheReader;
import io.github.jaeseongs95.sonarkotranslator.cache.L10nCacheReloader;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class L10nAdminController {

    private final L10nCacheReader cacheReader;
    private final L10nCacheReloader cacheReloader;

    public L10nAdminController(L10nCacheReader cacheReader, L10nCacheReloader cacheReloader) {
        this.cacheReader = cacheReader;
        this.cacheReloader = cacheReloader;
    }

    @PostMapping("/_l10n/reload")
    public ResponseEntity<Map<String, Object>> reload(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (!"127.0.0.1".equals(remote) && !"::1".equals(remote) && !"0:0:0:0:0:0:0:1".equals(remote)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", "Forbidden"));
        }
        boolean reloaded = cacheReloader.reload(true);
        CacheSnapshot snap = cacheReader.snapshot();
        return ResponseEntity.ok(Map.of(
                "reloaded", reloaded,
                "ruleNames", snap.ruleNames().size(),
                "ruleSections", snap.ruleSections().size(),
                "dashboards", snap.dashboards().size(),
                "uiMessages", snap.uiMessages().size(),
                "issueMessages", snap.issueMessages().size(),
                "issueTemplates", snap.issueTemplates().size()
        ));
    }
}
