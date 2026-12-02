package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerContainerBridgeTest {

    private static Path createStubBin(Path tempDir, String name, String windowsBody, String unixBody)
            throws IOException {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path bin = tempDir.resolve(name + (isWindows ? ".cmd" : ".sh")).toAbsolutePath();
        if (isWindows) {
            Files.writeString(bin, windowsBody);
        } else {
            Files.writeString(bin, unixBody);
            bin.toFile().setExecutable(true);
        }
        return bin;
    }

    @Test
    void validatesContainerNamesAndPaths(@TempDir Path tempDir) {
        L10nAppProperties props = new L10nAppProperties();
        props.setDockerBin(tempDir.resolve("docker").toAbsolutePath().toString());
        DockerContainerBridge bridge = new DockerContainerBridge(props, Duration.ofSeconds(5));

        for (String bad : new String[]{"-it", "--privileged", "sonar qube", "sonar:26", "sonar\nid", "", "   "}) {
            props.setSonarContainer(bad);
            assertThatThrownBy(bridge::resolveContainerName)
                    .isInstanceOf(IllegalArgumentException.class);
        }

        props.setSonarContainer("sonarqube_26.11-prod");
        bridge.resolveContainerName();

        assertThatThrownBy(() -> DockerContainerBridge.validateContainerPath(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DockerContainerBridge.validateContainerPath("relative/path"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DockerContainerBridge.validateContainerPath("/opt/../etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DockerContainerBridge.validateContainerPath("/opt/bad\npath"))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> DockerContainerBridge.validateContainerName(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> bridge.exec(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> bridge.exec("   "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DockerContainerBridge(props, Duration.ofSeconds(5), 0))
                .isInstanceOf(IllegalArgumentException.class);
        DockerContainerBridge nullTimeoutBridge = new DockerContainerBridge(props, null, 1024);
        assertThat(nullTimeoutBridge.resolveContainerName()).isEqualTo("sonarqube_26.11-prod");
        DockerContainerBridge nullJoinBridge = new DockerContainerBridge(props, Duration.ofSeconds(5), 1024, null);
        assertThat(nullJoinBridge.resolveContainerName()).isEqualTo("sonarqube_26.11-prod");
    }

    @Test
    void capturesNormalOutputAndFailsOnNonZeroExit(@TempDir Path tempDir) throws Exception {
        Path okBin = createStubBin(
                tempDir,
                "ok-docker",
                "@echo ok-line\r\n",
                "#!/bin/sh\necho ok-line\n"
        );
        L10nAppProperties props = new L10nAppProperties();
        props.setDockerBin(okBin.toString());
        props.setSonarContainer("sonarqube");

        DockerContainerBridge bridge = new DockerContainerBridge(props, Duration.ofSeconds(5), 1024);
        assertThat(bridge.exec("echo ok-line")).contains("ok-line");

        Path failBin = createStubBin(
                tempDir,
                "fail-docker",
                "@echo bad-exit\r\n@exit /b 2\r\n",
                "#!/bin/sh\necho bad-exit\nexit 2\n"
        );
        props.setDockerBin(failBin.toString());
        assertThatThrownBy(() -> bridge.exec("fail"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("docker exec failed");
    }

    @Test
    void terminatesProcessWhenStdoutExceedsMaxOutputBytes(@TempDir Path tempDir) throws Exception {
        String chunk = "X".repeat(256);
        Path noisyBin = createStubBin(
                tempDir,
                "noisy-docker",
                "@echo " + chunk + "\r\n",
                "#!/bin/sh\nprintf '%s\\n' '" + chunk + "'\n"
        );
        L10nAppProperties props = new L10nAppProperties();
        props.setDockerBin(noisyBin.toString());
        props.setSonarContainer("sonarqube");

        DockerContainerBridge smallCapBridge = new DockerContainerBridge(props, Duration.ofSeconds(5), 64);
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> smallCapBridge.exec("cat large"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("exceeded maximum allowed bytes");
        }

        Path okBin = createStubBin(
                tempDir,
                "exact-docker",
                "@echo exact-1234\r\n",
                "#!/bin/sh\nprintf 'exact-1234\\n'\n"
        );
        props.setDockerBin(okBin.toString());
        String baseline = new DockerContainerBridge(props, Duration.ofSeconds(5), 1024).exec("ok");
        int exactBytes = baseline.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;

        DockerContainerBridge exactCapBridge = new DockerContainerBridge(props, Duration.ofSeconds(5), exactBytes);
        assertThat(exactCapBridge.exec("ok")).isEqualTo(baseline);

        DockerContainerBridge oneBelowBridge = new DockerContainerBridge(props, Duration.ofSeconds(5), exactBytes - 1);
        assertThatThrownBy(() -> oneBelowBridge.exec("ok"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exceeded maximum allowed bytes");

        DockerContainerBridge maxIntCapBridge = new DockerContainerBridge(props, Duration.ofSeconds(5), Integer.MAX_VALUE);
        assertThat(maxIntCapBridge.exec("ok")).isEqualTo(baseline);
    }

    @Test
    void killsHungDockerProcessWhenTimeoutElapses(@TempDir Path tempDir) throws Exception {
        Path slowBin = createStubBin(
                tempDir,
                "slow-docker",
                "@powershell -NoProfile -Command \"Start-Sleep -Seconds 5\"\r\n",
                "#!/bin/sh\nsleep 5\n"
        );

        L10nAppProperties props = new L10nAppProperties();
        props.setDockerBin(slowBin.toString());
        props.setSonarContainer("sonarqube");

        DockerContainerBridge shortTimeoutBridge = new DockerContainerBridge(props, Duration.ofMillis(200));
        assertThatThrownBy(() -> shortTimeoutBridge.exec("echo hi"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("timed out");
    }

    @Test
    void failsAndCleansUpWhenGrandchildHoldsStdoutOpenAfterExit(@TempDir Path tempDir) throws Exception {
        Path leakingBin = createStubBin(
                tempDir,
                "leaking-docker",
                "@echo partial-out\r\n@start /b powershell -NoProfile -Command \"Start-Sleep -Seconds 4\"\r\n@exit /b 0\r\n",
                "#!/bin/sh\necho partial-out\n(sleep 4) &\nexit 0\n"
        );
        L10nAppProperties props = new L10nAppProperties();
        props.setDockerBin(leakingBin.toString());
        props.setSonarContainer("sonarqube");

        DockerContainerBridge shortJoinBridge = new DockerContainerBridge(
                props, Duration.ofSeconds(5), 1024, Duration.ofMillis(300));
        long start1 = System.nanoTime();
        assertThatThrownBy(() -> shortJoinBridge.exec("ok"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("output stream did not close");
        long elapsedMs1 = (System.nanoTime() - start1) / 1_000_000L;
        assertThat(elapsedMs1).isLessThan(2500L);

        String big = "Z".repeat(128);
        Path noisyLeakingBin = createStubBin(
                tempDir,
                "noisy-leaking-docker",
                "@echo " + big + "\r\n@start /b powershell -NoProfile -Command \"Start-Sleep -Seconds 4\"\r\n@exit /b 0\r\n",
                "#!/bin/sh\nprintf '%s\\n' '" + big + "'\n(sleep 4) &\nexit 0\n"
        );
        props.setDockerBin(noisyLeakingBin.toString());

        DockerContainerBridge capAndJoinBridge = new DockerContainerBridge(
                props, Duration.ofSeconds(5), 64, Duration.ofMillis(300));
        long start2 = System.nanoTime();
        assertThatThrownBy(() -> capAndJoinBridge.exec("cat large"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("exceeded maximum allowed bytes");
        long elapsedMs2 = (System.nanoTime() - start2) / 1_000_000L;
        assertThat(elapsedMs2).isLessThan(2500L);
    }
}
