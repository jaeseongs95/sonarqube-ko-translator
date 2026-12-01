package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerContainerBridgeTest {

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

        assertThatThrownBy(() -> bridge.exec("   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void killsHungDockerProcessWhenTimeoutElapses(@TempDir Path tempDir) throws Exception {
        boolean isWindows = System.getProperty("os.name", "").toLowerCase().contains("win");
        Path slowBin = tempDir.resolve(isWindows ? "slow-docker.cmd" : "slow-docker.sh").toAbsolutePath();
        if (isWindows) {
            Files.writeString(slowBin, "@powershell -NoProfile -Command \"Start-Sleep -Seconds 5\"\r\n");
        } else {
            Files.writeString(slowBin, "#!/bin/sh\nsleep 5\n");
            slowBin.toFile().setExecutable(true);
        }

        L10nAppProperties props = new L10nAppProperties();
        props.setDockerBin(slowBin.toString());
        props.setSonarContainer("sonarqube");

        DockerContainerBridge shortTimeoutBridge = new DockerContainerBridge(props, Duration.ofMillis(200));
        assertThatThrownBy(() -> shortTimeoutBridge.exec("echo hi"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("timed out");
    }
}
