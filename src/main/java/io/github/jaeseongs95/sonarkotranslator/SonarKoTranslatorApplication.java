package io.github.jaeseongs95.sonarkotranslator;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import io.github.jaeseongs95.sonarkotranslator.service.PluginJarBuilderService;
import io.github.jaeseongs95.sonarkotranslator.service.SeedService;
import io.github.jaeseongs95.sonarkotranslator.service.SyncService;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(L10nAppProperties.class)
public class SonarKoTranslatorApplication {

    private static final Set<String> CLI_COMMANDS = Set.of(
            "sync", "import-ui", "build-jar", "extract-rules", "reconstruct-rules", "export-seed", "import-seed"
    );

    public static void main(String[] args) {
        if (args.length > 0 && CLI_COMMANDS.contains(args[0])) {
            var ctx = new SpringApplicationBuilder(SonarKoTranslatorApplication.class)
                    .web(WebApplicationType.NONE)
                    .properties("spring.main.banner-mode=off")
                    .run(args);
            System.exit(SpringApplication.exit(ctx, () -> 0));
            return;
        }
        SpringApplication.run(SonarKoTranslatorApplication.class, args);
    }

    @Bean
    ApplicationRunner cliRunner(
            SyncService syncService,
            PluginJarBuilderService jarBuilder,
            SeedService seedService
    ) {
        return args -> {
            String[] raw = args.getSourceArgs();
            if (raw.length == 0 || !CLI_COMMANDS.contains(raw[0])) {
                return;
            }
            String cmd = raw[0];
            Map<String, String> opts = parseFlags(raw, 1);
            switch (cmd) {
                case "sync" -> syncService.syncAll(
                        opts.getOrDefault("--scope", "all"),
                        opts.get("--settings-json")
                );
                case "import-ui" -> seedService.importUi(Path.of(requireOpt(opts, "--in")));
                case "build-jar" -> jarBuilder.buildJar(opts.get("--orig-jar"), opts.get("--out-jar"));
                case "extract-rules" -> seedService.extractRules(Path.of(opts.getOrDefault("--out", "/tmp/rule_dom_segments.jsonl.gz")));
                case "reconstruct-rules" -> seedService.reconstructRules(Path.of(requireOpt(opts, "--in")));
                case "export-seed" -> seedService.exportSeed(Path.of(opts.getOrDefault("--out-dir", "/opt/sonarqube-l10n/seed")));
                case "import-seed" -> seedService.importSeed(Path.of(opts.getOrDefault("--seed-dir", "/opt/sonarqube-l10n/seed")));
                default -> throw new IllegalArgumentException("Unknown command: " + cmd);
            }
        };
    }

    private static Map<String, String> parseFlags(String[] raw, int start) {
        Map<String, String> map = new HashMap<>();
        for (int i = start; i < raw.length; i++) {
            if (raw[i].startsWith("--") && i + 1 < raw.length) {
                map.put(raw[i], raw[i + 1]);
                i++;
            }
        }
        return map;
    }

    private static String requireOpt(Map<String, String> opts, String key) {
        String v = opts.get(key);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("Missing required option: " + key);
        }
        return v;
    }
}
