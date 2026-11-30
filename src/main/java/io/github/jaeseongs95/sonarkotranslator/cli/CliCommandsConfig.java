package io.github.jaeseongs95.sonarkotranslator.cli;

import io.github.jaeseongs95.sonarkotranslator.seed.IssueTranslationService;
import io.github.jaeseongs95.sonarkotranslator.seed.RuleSegmentService;
import io.github.jaeseongs95.sonarkotranslator.seed.SeedArchiveService;
import io.github.jaeseongs95.sonarkotranslator.seed.UiTranslationImportService;
import io.github.jaeseongs95.sonarkotranslator.service.PluginJarBuilderService;
import io.github.jaeseongs95.sonarkotranslator.sync.SyncService;
import java.nio.file.Path;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CliCommandsConfig {

    @FunctionalInterface
    interface ThrowingOptionsConsumer {
        void accept(Map<String, String> options) throws Exception;
    }

    private static CliCommand command(String name, ThrowingOptionsConsumer handler) {
        return new CliCommand() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public void execute(Map<String, String> options) throws Exception {
                handler.accept(options);
            }
        };
    }

    @Bean
    CliCommand syncCommand(SyncService syncService) {
        return command("sync", opts -> syncService.syncAll(
                opts.getOrDefault("--scope", "all"),
                opts.get("--settings-json")
        ));
    }

    @Bean
    CliCommand importUiCommand(UiTranslationImportService uiImportService) {
        return command("import-ui", opts ->
                uiImportService.importUi(Path.of(CliDispatcher.requireOpt(opts, "--in"))));
    }

    @Bean
    CliCommand buildJarCommand(PluginJarBuilderService jarBuilder) {
        return command("build-jar", opts ->
                jarBuilder.buildJar(opts.get("--orig-jar"), opts.get("--out-jar")));
    }

    @Bean
    CliCommand extractRulesCommand(RuleSegmentService ruleSegmentService) {
        return command("extract-rules", opts -> ruleSegmentService.extractRules(
                Path.of(opts.getOrDefault("--out", "/tmp/rule_dom_segments.jsonl.gz"))));
    }

    @Bean
    CliCommand reconstructRulesCommand(RuleSegmentService ruleSegmentService) {
        return command("reconstruct-rules", opts ->
                ruleSegmentService.reconstructRules(Path.of(CliDispatcher.requireOpt(opts, "--in"))));
    }

    @Bean
    CliCommand exportSeedCommand(SeedArchiveService seedArchiveService) {
        return command("export-seed", opts -> seedArchiveService.exportSeed(
                Path.of(opts.getOrDefault("--out-dir", "/opt/sonarqube-l10n/seed"))));
    }

    @Bean
    CliCommand importSeedCommand(SeedArchiveService seedArchiveService) {
        return command("import-seed", opts -> seedArchiveService.importSeed(
                Path.of(opts.getOrDefault("--seed-dir", "/opt/sonarqube-l10n/seed"))));
    }

    @Bean
    CliCommand extractIssuesCommand(IssueTranslationService issueTranslationService) {
        return command("extract-issues", opts -> issueTranslationService.extractIssues(
                Path.of(opts.getOrDefault("--out", "/tmp/issue_msg_segments.jsonl.gz"))));
    }

    @Bean
    CliCommand importIssuesCommand(IssueTranslationService issueTranslationService) {
        return command("import-issues", opts ->
                issueTranslationService.importIssues(Path.of(CliDispatcher.requireOpt(opts, "--in"))));
    }
}
