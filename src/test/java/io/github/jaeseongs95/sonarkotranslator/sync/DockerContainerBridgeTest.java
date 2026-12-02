package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerContainerBridgeTest {

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase().contains("win");
    }

    private static Path createStubBin(Path tempDir, String name, String windowsBody, String unixBody)
            throws IOException {
        boolean win = isWindows();
        Path bin = tempDir.resolve(name + (win ? ".cmd" : ".sh")).toAbsolutePath();
        if (win) {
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

    private static long waitForPidFile(Path pidFile, long timeoutMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (System.nanoTime() < deadline) {
            if (Files.exists(pidFile)) {
                String txt = Files.readString(pidFile).trim();
                if (!txt.isEmpty()) {
                    return Long.parseLong(txt);
                }
            }
            Thread.sleep(25);
        }
        throw new AssertionError("PID file not written within " + timeoutMs + "ms: " + pidFile);
    }

    private static void assertPidTerminated(Path pidFile) throws Exception {
        long pid = waitForPidFile(pidFile, 1000);
        ProcessHandle.of(pid).ifPresent(ph -> {
            try {
                ph.onExit().orTimeout(1, TimeUnit.SECONDS).join();
            } catch (CompletionException ignored) {
                // Handled by assertion below
            }
        });
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false))
                .as("Grandchild PID %s should be terminated", pid)
                .isFalse();
    }

    private static void assertNoLiveReaderThreads() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500);
        boolean alive = true;
        while (System.nanoTime() < deadline) {
            alive = Thread.getAllStackTraces().keySet().stream()
                    .anyMatch(t -> DockerContainerBridge.READER_THREAD_NAME.equals(t.getName()) && t.isAlive());
            if (!alive) {
                return;
            }
            Thread.sleep(20);
        }
        assertThat(alive).as("No docker-stdout-reader threads should remain alive").isFalse();
    }

    private static void killAndWaitPidFile(Path pidFile) throws Exception {
        if (!Files.exists(pidFile)) {
            return;
        }
        String txt = Files.readString(pidFile).trim();
        if (!txt.isEmpty()) {
            long pid = Long.parseLong(txt);
            ProcessHandle.of(pid).ifPresent(ph -> {
                ph.descendants().forEach(ProcessHandle::destroyForcibly);
                ph.destroyForcibly();
                try {
                    ph.onExit().orTimeout(2, TimeUnit.SECONDS).join();
                } catch (CompletionException ignored) {
                    // Best-effort cleanup
                }
            });
        }
    }

    @Test
    void terminatesDescendantProcessTreeAndReaderOnTimeoutAndOverflow(@TempDir Path tempDir) throws Exception {
        Path holdPs1 = tempDir.resolve("parent-alive-hold.ps1");
        Files.writeString(holdPs1, "$PID | Set-Content -Path $args[0]\r\nStart-Sleep -Seconds 5\r\n");

        Path pid1 = tempDir.resolve("desc-timeout.pid");
        Path pid2 = tempDir.resolve("desc-overflow.pid");

        try {
            Path timeoutBin = createStubBin(
                    tempDir,
                    "desc-timeout-docker",
                    "@start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pid1 + "\"\r\n"
                            + "@powershell -NoProfile -Command \"for($i=0;$i -lt 60 -and !(Test-Path '" + pid1
                            + "');$i++){Start-Sleep -Milliseconds 50}\"\r\n"
                            + "@powershell -NoProfile -Command \"Start-Sleep -Seconds 5\"\r\n",
                    "#!/bin/sh\nsleep 5 &\necho $! > '" + pid1 + "'\nwait\n"
            );
            L10nAppProperties props = new L10nAppProperties();
            props.setDockerBin(timeoutBin.toString());
            props.setSonarContainer("sonarqube");

            DockerContainerBridge shortTimeoutBridge = new DockerContainerBridge(
                    props, Duration.ofMillis(500), 1024, Duration.ofMillis(300));
            long start1 = System.nanoTime();
            assertThatThrownBy(() -> shortTimeoutBridge.exec("sleep"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("timed out");
            long elapsed1 = (System.nanoTime() - start1) / 1_000_000L;
            assertThat(elapsed1).isLessThan(2000L);
            assertPidTerminated(pid1);
            assertNoLiveReaderThreads();

            String big = "Z".repeat(128);
            Path overflowBin = createStubBin(
                    tempDir,
                    "desc-overflow-docker",
                    "@start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pid2 + "\"\r\n"
                            + "@powershell -NoProfile -Command \"for($i=0;$i -lt 60 -and !(Test-Path '" + pid2
                            + "');$i++){Start-Sleep -Milliseconds 50}\"\r\n"
                            + "@echo " + big + "\r\n"
                            + "@powershell -NoProfile -Command \"Start-Sleep -Seconds 5\"\r\n",
                    "#!/bin/sh\nsleep 5 &\necho $! > '" + pid2 + "'\nprintf '%s\\n' '" + big + "'\nwait\n"
            );
            props.setDockerBin(overflowBin.toString());

            DockerContainerBridge overflowBridge = new DockerContainerBridge(
                    props, Duration.ofSeconds(5), 64, Duration.ofMillis(300));
            long start2 = System.nanoTime();
            assertThatThrownBy(() -> overflowBridge.exec("cat large"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("exceeded maximum allowed bytes");
            long elapsed2 = (System.nanoTime() - start2) / 1_000_000L;
            assertThat(elapsed2).isLessThan(2500L);
            assertPidTerminated(pid2);
            assertNoLiveReaderThreads();
        } finally {
            killAndWaitPidFile(pid1);
            killAndWaitPidFile(pid2);
        }
    }

    @Test
    void failsAndCleansUpWhenGrandchildHoldsStdoutOpenAfterExit(@TempDir Path tempDir) throws Exception {
        Path holdPs1 = tempDir.resolve("hold.ps1");
        Files.writeString(holdPs1, "$PID | Set-Content -Path $args[0]\r\nStart-Sleep -Seconds 5\r\n");

        Path pidA = tempDir.resolve("grandchild-a.pid");
        Path leakingBin = createStubBin(
                tempDir,
                "leaking-docker",
                "@start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pidA + "\"\r\n"
                        + "@powershell -NoProfile -Command \"for($i=0;$i -lt 60 -and !(Test-Path '" + pidA
                        + "');$i++){Start-Sleep -Milliseconds 50}\"\r\n"
                        + "@echo partial-out\r\n"
                        + "@exit /b 0\r\n",
                "#!/bin/sh\nsleep 5 &\necho $! > '" + pidA + "'\necho partial-out\nexit 0\n"
        );
        L10nAppProperties props = new L10nAppProperties();
        props.setDockerBin(leakingBin.toString());
        props.setSonarContainer("sonarqube");

        try {
            DockerContainerBridge shortJoinBridge = new DockerContainerBridge(
                    props, Duration.ofSeconds(5), 1024, Duration.ofMillis(300));
            long start1 = System.nanoTime();
            assertThatThrownBy(() -> shortJoinBridge.exec("ok"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("output stream did not close");
            long elapsedMs1 = (System.nanoTime() - start1) / 1_000_000L;
            assertThat(elapsedMs1).isLessThan(2500L);
            if (isWindows()) {
                assertPidTerminated(pidA);
            } else {
                killAndWaitPidFile(pidA);
            }
            assertNoLiveReaderThreads();

            Path overflowPs1 = tempDir.resolve("overflow.ps1");
            String big = "Z".repeat(128);
            Files.writeString(
                    overflowPs1,
                    "$PID | Set-Content -Path $args[0]\r\n"
                            + "for($i=0;$i -lt 40 -and !(Test-Path $args[1]);$i++){Start-Sleep -Milliseconds 50}\r\n"
                            + "Start-Sleep -Milliseconds 100\r\n"
                            + "Write-Output '" + big + "'\r\n"
                            + "Start-Sleep -Seconds 5\r\n"
            );
            Path pidB = tempDir.resolve("grandchild-b.pid");
            Path doneB = tempDir.resolve("child-b.done");
            Path postExitOverflowBin = createStubBin(
                    tempDir,
                    "post-exit-overflow-docker",
                    "@start /b powershell -NoProfile -File \"" + overflowPs1 + "\" \"" + pidB + "\" \"" + doneB + "\"\r\n"
                            + "@powershell -NoProfile -Command \"for($i=0;$i -lt 60 -and !(Test-Path '" + pidB
                            + "');$i++){Start-Sleep -Milliseconds 50}\"\r\n"
                            + "@echo ok\r\n"
                            + "@echo done > \"" + doneB + "\"\r\n"
                            + "@exit /b 0\r\n",
                    "#!/bin/sh\n"
                            + "sh -c 'while [ ! -f \"$1\" ]; do sleep 0.05; done; sleep 0.1; printf \"%s\\n\" \"$2\"; exec sleep 5' _ '"
                            + doneB + "' '" + big + "' &\n"
                            + "echo $! > '" + pidB + "'\n"
                            + "echo ok\ntouch '" + doneB + "'\nexit 0\n"
            );
            props.setDockerBin(postExitOverflowBin.toString());

            DockerContainerBridge capAfterExitBridge = new DockerContainerBridge(
                    props, Duration.ofSeconds(5), 64, Duration.ofSeconds(3));
            long start2 = System.nanoTime();
            assertThatThrownBy(() -> capAfterExitBridge.exec("cat large"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("exceeded maximum allowed bytes");
            long elapsedMs2 = (System.nanoTime() - start2) / 1_000_000L;
            assertThat(elapsedMs2).isLessThan(3000L);
            if (isWindows()) {
                assertPidTerminated(pidB);
            } else {
                killAndWaitPidFile(pidB);
            }
            assertNoLiveReaderThreads();
        } finally {
            killAndWaitPidFile(pidA);
            killAndWaitPidFile(tempDir.resolve("grandchild-b.pid"));
        }
    }

    @Test
    void doesNotBlockCallerWhenEscapedPipeHolderOutlivesChild(@TempDir Path tempDir) throws Exception {
        Path holdPs1 = tempDir.resolve("escaped-hold.ps1");
        Files.writeString(holdPs1, "$PID | Set-Content -Path $args[0]\r\nStart-Sleep -Seconds 5\r\n");

        Path pid1 = tempDir.resolve("escaped-1.pid");
        Path pid2 = tempDir.resolve("escaped-2.pid");
        Path pid3 = tempDir.resolve("escaped-3.pid");

        try {
            Path escapedJoinBin = createStubBin(
                    tempDir,
                    "escaped-join-docker",
                    "@cmd.exe /c start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pid1 + "\"\r\n"
                            + "@powershell -NoProfile -Command \"for($i=0;$i -lt 60 -and !(Test-Path '" + pid1
                            + "');$i++){Start-Sleep -Milliseconds 50}\"\r\n"
                            + "@echo hi\r\n"
                            + "@exit /b 0\r\n",
                    "#!/bin/sh\nsh -c 'sleep 5 & echo $! > \"$1\"' _ '" + pid1 + "'\necho hi\nexit 0\n"
            );
            L10nAppProperties props = new L10nAppProperties();
            props.setDockerBin(escapedJoinBin.toString());
            props.setSonarContainer("sonarqube");

            DockerContainerBridge shortJoinBridge = new DockerContainerBridge(
                    props, Duration.ofSeconds(5), 1024, Duration.ofMillis(300));
            long start1 = System.nanoTime();
            assertThatThrownBy(() -> shortJoinBridge.exec("ok"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("output stream did not close");
            long elapsed1 = (System.nanoTime() - start1) / 1_000_000L;
            assertThat(elapsed1).isLessThan(2000L);

            Path escapedTimeoutBin = createStubBin(
                    tempDir,
                    "escaped-timeout-docker",
                    "@cmd.exe /c start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pid2 + "\"\r\n"
                            + "@powershell -NoProfile -Command \"Start-Sleep -Seconds 5\"\r\n",
                    "#!/bin/sh\nsh -c 'sleep 5 & echo $! > \"$1\"' _ '" + pid2 + "'\nsleep 5\n"
            );
            props.setDockerBin(escapedTimeoutBin.toString());

            DockerContainerBridge shortTimeoutBridge = new DockerContainerBridge(
                    props, Duration.ofMillis(500), 1024, Duration.ofMillis(300));
            long start2 = System.nanoTime();
            assertThatThrownBy(() -> shortTimeoutBridge.exec("ok"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("timed out");
            long elapsed2 = (System.nanoTime() - start2) / 1_000_000L;
            assertThat(elapsed2).isLessThan(2000L);

            Path escapedInterruptBin = createStubBin(
                    tempDir,
                    "escaped-interrupt-docker",
                    "@cmd.exe /c start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pid3 + "\"\r\n"
                            + "@powershell -NoProfile -Command \"Start-Sleep -Seconds 5\"\r\n",
                    "#!/bin/sh\nsh -c 'sleep 5 & echo $! > \"$1\"' _ '" + pid3 + "'\nsleep 5\n"
            );
            props.setDockerBin(escapedInterruptBin.toString());

            DockerContainerBridge longTimeoutBridge = new DockerContainerBridge(
                    props, Duration.ofSeconds(10), 1024, Duration.ofMillis(300));
            Thread caller = Thread.currentThread();
            AtomicLong interruptAt = new AtomicLong();
            Thread interrupter = Thread.ofPlatform().daemon(true).start(() -> {
                try {
                    waitForPidFile(pid3, 3000);
                    interruptAt.set(System.nanoTime());
                    caller.interrupt();
                } catch (Exception ignored) {
                    // Handled if exec exits unexpectedly
                }
            });
            try {
                assertThatThrownBy(() -> longTimeoutBridge.exec("ok"))
                        .isInstanceOf(InterruptedException.class);
                Thread.interrupted();
                long elapsedAfterInterrupt = (System.nanoTime() - interruptAt.get()) / 1_000_000L;
                assertThat(elapsedAfterInterrupt).isLessThan(1000L);
            } finally {
                Thread.interrupted();
                interrupter.join(1000);
            }
        } finally {
            killAndWaitPidFile(pid1);
            killAndWaitPidFile(pid2);
            killAndWaitPidFile(pid3);
            assertNoLiveReaderThreads();
        }
    }
}
