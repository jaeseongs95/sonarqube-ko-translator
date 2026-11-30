package io.github.jaeseongs95.sonarkotranslator.cli;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.jaeseongs95.sonarkotranslator.seed.IssueTranslationService;
import io.github.jaeseongs95.sonarkotranslator.seed.RuleSegmentService;
import io.github.jaeseongs95.sonarkotranslator.seed.SeedArchiveService;
import io.github.jaeseongs95.sonarkotranslator.seed.UiTranslationImportService;
import io.github.jaeseongs95.sonarkotranslator.service.PluginJarBuilderService;
import io.github.jaeseongs95.sonarkotranslator.sync.SyncService;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class CliDispatcherTest {

    @Test
    void dispatchesAllRegisteredCommandsAndValidatesFlags() throws Exception {
        SyncService sync = mock(SyncService.class);
        UiTranslationImportService uiImport = mock(UiTranslationImportService.class);
        PluginJarBuilderService jar = mock(PluginJarBuilderService.class);
        RuleSegmentService ruleSegs = mock(RuleSegmentService.class);
        SeedArchiveService seedArchive = mock(SeedArchiveService.class);
        IssueTranslationService issueService = mock(IssueTranslationService.class);

        CliCommandsConfig cfg = new CliCommandsConfig();
        CliDispatcher dispatcher = new CliDispatcher(List.of(
                cfg.syncCommand(sync),
                cfg.importUiCommand(uiImport),
                cfg.buildJarCommand(jar),
                cfg.extractRulesCommand(ruleSegs),
                cfg.reconstructRulesCommand(ruleSegs),
                cfg.exportSeedCommand(seedArchive),
                cfg.importSeedCommand(seedArchive),
                cfg.extractIssuesCommand(issueService),
                cfg.importIssuesCommand(issueService)
        ));

        dispatcher.run(new DefaultApplicationArguments());
        dispatcher.run(new DefaultApplicationArguments("--server.port=9000"));
        verifyNoInteractions(sync, uiImport, jar, ruleSegs, seedArchive, issueService);

        dispatcher.run(new DefaultApplicationArguments("sync", "--scope", "rules", "--settings-json", "/tmp/s.json"));
        verify(sync).syncAll("rules", "/tmp/s.json");

        dispatcher.run(new DefaultApplicationArguments("import-ui", "--in", "/tmp/ui.json"));
        verify(uiImport).importUi(Path.of("/tmp/ui.json"));

        dispatcher.run(new DefaultApplicationArguments("build-jar", "--orig-jar", "/tmp/o.jar", "--out-jar", "/tmp/t.jar"));
        verify(jar).buildJar("/tmp/o.jar", "/tmp/t.jar");

        dispatcher.run(new DefaultApplicationArguments("extract-rules", "--out", "/tmp/ext.jsonl.gz"));
        verify(ruleSegs).extractRules(Path.of("/tmp/ext.jsonl.gz"));

        dispatcher.run(new DefaultApplicationArguments("reconstruct-rules", "--in", "/tmp/rec.json.gz"));
        verify(ruleSegs).reconstructRules(Path.of("/tmp/rec.json.gz"));

        dispatcher.run(new DefaultApplicationArguments("export-seed", "--out-dir", "/tmp/seed"));
        verify(seedArchive).exportSeed(Path.of("/tmp/seed"));

        dispatcher.run(new DefaultApplicationArguments("import-seed", "--seed-dir", "/tmp/seed"));
        verify(seedArchive).importSeed(Path.of("/tmp/seed"));

        dispatcher.run(new DefaultApplicationArguments("extract-issues", "--out", "/tmp/issues.jsonl.gz"));
        verify(issueService).extractIssues(Path.of("/tmp/issues.jsonl.gz"));

        dispatcher.run(new DefaultApplicationArguments("import-issues", "--in", "/tmp/issues-ko.json.gz"));
        verify(issueService).importIssues(Path.of("/tmp/issues-ko.json.gz"));

        DefaultApplicationArguments unknownCmd = new DefaultApplicationArguments("unknown-cmd");
        assertThrows(IllegalArgumentException.class, () -> dispatcher.run(unknownCmd));

        DefaultApplicationArguments oddFlag = new DefaultApplicationArguments("sync", "--scope");
        dispatcher.run(oddFlag);
        verify(sync).syncAll("all", null);

        DefaultApplicationArguments missingFlag = new DefaultApplicationArguments("import-ui", "--in");
        assertThrows(IllegalArgumentException.class, () -> dispatcher.run(missingFlag));

        DefaultApplicationArguments blankFlag = new DefaultApplicationArguments("import-ui", "--in", "  ");
        assertThrows(IllegalArgumentException.class, () -> dispatcher.run(blankFlag));
    }
}
