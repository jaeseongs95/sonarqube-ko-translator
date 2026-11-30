package io.github.jaeseongs95.sonarkotranslator;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.jaeseongs95.sonarkotranslator.service.PluginJarBuilderService;
import io.github.jaeseongs95.sonarkotranslator.service.SeedService;
import io.github.jaeseongs95.sonarkotranslator.service.SyncService;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;

class SonarKoTranslatorApplicationTest {

    @Test
    void dispatchesAllCliCommandsAndValidatesRequiredFlags() throws Exception {
        SyncService sync = mock(SyncService.class);
        PluginJarBuilderService jar = mock(PluginJarBuilderService.class);
        SeedService seed = mock(SeedService.class);

        SonarKoTranslatorApplication app = new SonarKoTranslatorApplication();
        var runner = app.cliRunner(sync, jar, seed);

        runner.run(new DefaultApplicationArguments());
        runner.run(new DefaultApplicationArguments("--server.port=9000"));
        verifyNoInteractions(sync, jar, seed);

        runner.run(new DefaultApplicationArguments("sync", "--scope", "rules", "--settings-json", "/tmp/s.json"));
        verify(sync).syncAll("rules", "/tmp/s.json");

        runner.run(new DefaultApplicationArguments("import-ui", "--in", "/tmp/ui.json"));
        verify(seed).importUi(Path.of("/tmp/ui.json"));

        runner.run(new DefaultApplicationArguments("build-jar", "--orig-jar", "/tmp/o.jar", "--out-jar", "/tmp/t.jar"));
        verify(jar).buildJar("/tmp/o.jar", "/tmp/t.jar");

        runner.run(new DefaultApplicationArguments("extract-rules", "--out", "/tmp/ext.jsonl.gz"));
        verify(seed).extractRules(Path.of("/tmp/ext.jsonl.gz"));

        runner.run(new DefaultApplicationArguments("reconstruct-rules", "--in", "/tmp/rec.json.gz"));
        verify(seed).reconstructRules(Path.of("/tmp/rec.json.gz"));

        runner.run(new DefaultApplicationArguments("export-seed", "--out-dir", "/tmp/seed"));
        verify(seed).exportSeed(Path.of("/tmp/seed"));

        runner.run(new DefaultApplicationArguments("import-seed", "--seed-dir", "/tmp/seed"));
        verify(seed).importSeed(Path.of("/tmp/seed"));

        DefaultApplicationArguments missingFlag = new DefaultApplicationArguments("import-ui", "--in");
        assertThrows(IllegalArgumentException.class, () -> runner.run(missingFlag));

        DefaultApplicationArguments blankFlag = new DefaultApplicationArguments("import-ui", "--in", "  ");
        assertThrows(IllegalArgumentException.class, () -> runner.run(blankFlag));
    }
}
