package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Assumptions;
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

        assertThat(bridge.resolveDockerBin()).isNotBlank();
        for (String badBin : new String[]{
                null,
                "",
                "   ",
                "a",
                "relative/docker",
                "\\\\evil.example\\share\\docker.exe",
                "//evil.example/share/docker.exe",
                "\\/evil.example/share/docker.exe",
                "/\\evil.example\\share\\docker.exe",
                "\\\\?\\C:\\Program Files\\Docker\\docker.exe",
                "\\\\.\\pipe\\docker_engine",
                "C:",
                "C:docker.exe",
                "D:..\\docker.exe",
                "/usr/bin/docker\n",
                "/usr/bin/docker\0",
                "C:\\CON",
                "C:\\con.exe",
                "C:\\PRN .txt",
                "C:\\AUX:stream",
                "C:\\NUL",
                "C:\\COM1.exe",
                "C:\\COM9",
                "C:\\COM\u00B9",
                "C:\\com\u00B2.exe",
                "C:\\COM\u00B3 .cmd",
                "C:\\LPT1.bat",
                "C:\\LPT9",
                "C:\\LPT\u00B9",
                "C:\\lpt\u00B2.bat",
                "C:\\LPT\u00B3 .exe",
                "C:\\CON\\docker.exe",
                "/usr/bin/nul",
                "/usr/bin/com\u00B2",
                "/usr/bin/lpt\u00B3.sh"
        }) {
            props.setDockerBin(badBin);
            assertThatThrownBy(bridge::resolveDockerBin)
                    .isInstanceOf(IllegalArgumentException.class);
        }

        // ADS colon-stripping branch & superscript device names must fail specifically on reserved-device check
        for (String reservedAdsOrSuperscript : new String[]{
                "/opt/AUX:stream",
                "/opt/com1:ads",
                "/opt/COM\u00B9",
                "/opt/com\u00B2.exe",
                "/opt/LPT\u00B3 :alt",
                "C:\\AUX:stream",
                "C:\\CON :ads.txt",
                "C:\\COM\u00B9",
                "C:\\COM\u00B2.exe",
                "C:\\LPT\u00B2.bat"
        }) {
            props.setDockerBin(reservedAdsOrSuperscript);
            assertThatThrownBy(bridge::resolveDockerBin)
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Windows reserved device name");
        }
        for (String allowedName : new String[]{"com10.exe", "null.exe", "console-docker.exe"}) {
            Path allowedPath = tempDir.resolve("console").resolve(allowedName).toAbsolutePath().normalize();
            props.setDockerBin(allowedPath.toString());
            assertThat(bridge.resolveDockerBin()).isEqualTo(allowedPath.toString());
        }
        assertThatThrownBy(() -> DockerContainerBridge.validateNormalizedBinPath(Path.of("relative/docker")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DockerContainerBridge.validateNormalizedBinPath(tempDir.resolve("CON").toAbsolutePath()))
                .isInstanceOf(IllegalArgumentException.class);
        if (isWindows()) {
            assertThatThrownBy(() -> DockerContainerBridge.validateNormalizedBinPath(
                    Path.of("\\\\evil.example\\share\\docker.exe")))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void validatesWorkDirAndNormalizesCopyDestination(@TempDir Path tempDir) throws Exception {
        L10nAppProperties props = new L10nAppProperties();
        DockerContainerBridge bridge = new DockerContainerBridge(props, Duration.ofSeconds(5));

        for (String badWorkDir : new String[]{
                null,
                "",
                "   ",
                "/tmp/bad\nwork",
                "\\\\evil.example\\share\\work",
                "//evil.example/share/work",
                "\\/evil.example/share/work",
                "/\\evil.example\\share\\work",
                "\\\\?\\C:\\work",
                "\\\\.\\pipe\\work",
                "C:",
                "C:work",
                tempDir.resolve("CON").toAbsolutePath().toString(),
                tempDir.resolve("sub").resolve("lpt1.dir").toAbsolutePath().toString(),
                tempDir.resolve("COM\u00B9").toAbsolutePath().toString(),
                tempDir.resolve("com\u00B2.dir").toAbsolutePath().toString(),
                tempDir.resolve("LPT\u00B3").toAbsolutePath().toString(),
                "/opt/AUX:stream"
        }) {
            props.setWorkDir(badWorkDir);
            assertThatThrownBy(() -> bridge.createWorkTempFile("pre-", ".tmp"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        for (String reservedWorkDir : new String[]{
                "/opt/AUX:stream",
                "/opt/COM\u00B9",
                "/opt/lpt\u00B2.dir",
                "C:\\AUX:stream",
                "C:\\COM\u00B2"
        }) {
            props.setWorkDir(reservedWorkDir);
            assertThatThrownBy(bridge::resolveWorkDir)
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Windows reserved device name");
        }

        Path unnormalizedWorkDir = tempDir.resolve("nested").resolve("..").resolve("work");
        props.setWorkDir(unnormalizedWorkDir.toString());
        Path created = bridge.createWorkTempFile("sq-", ".tmp");
        assertThat(created).exists();
        assertThat(created.isAbsolute()).isTrue();
        assertThat(created.toString()).doesNotContain("..");
        assertThat(created.getParent()).isEqualTo(unnormalizedWorkDir.toAbsolutePath().normalize());
        Files.deleteIfExists(created);

        assertThatThrownBy(() -> DockerContainerBridge.validateDestinationPath(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> bridge.copyFromContainer("/opt/app.jar", unnormalizedWorkDir.resolve("x.jar"), -1))
                .isInstanceOf(IllegalArgumentException.class);
        for (String badDest : new String[]{
                "\\\\evil.example\\share\\out.jar",
                "//evil.example/share/out.jar",
                "\\/evil.example/share/out.jar",
                "/\\evil.example\\share\\out.jar",
                "CON",
                tempDir.resolve("aux.jar").toAbsolutePath().toString(),
                tempDir.resolve("COM\u00B9").toAbsolutePath().toString(),
                tempDir.resolve("com\u00B2.jar").toAbsolutePath().toString(),
                tempDir.resolve("LPT\u00B3.jar").toAbsolutePath().toString()
        }) {
            assertThatThrownBy(() -> bridge.copyFromContainer("/opt/app.jar", Path.of(badDest)))
                    .isExactlyInstanceOf(IllegalArgumentException.class);
        }
        if (!isWindows()) {
            assertThatThrownBy(() -> DockerContainerBridge.validateDestinationPath(Path.of("/opt/AUX:stream")))
                    .isExactlyInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Windows reserved device name");
        }
        assertThatThrownBy(() -> DockerContainerBridge.validateDestinationPath(
                tempDir.resolve("LPT\u00B2.jar").toAbsolutePath()))
                .isExactlyInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Windows reserved device name");

        // Destination outside work-dir must be rejected
        assertThatThrownBy(() -> bridge.copyFromContainer("/opt/app.jar", tempDir.resolve("outside.jar")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("work-dir");

        Path argsLog = tempDir.resolve("cp-args.txt");
        Path tarFixture = tempDir.resolve("fixture.tar");
        Files.write(tarFixture, TestTarArchives.singleRegularFile("app.jar", "jar-bytes".getBytes(StandardCharsets.UTF_8)));
        Path stubBin = createTarStreamingStub(tempDir, "cp-args-docker", tarFixture, argsLog);
        props.setDockerBin(stubBin.toString());
        props.setSonarContainer("sonarqube");

        Path unnormalizedDest = unnormalizedWorkDir.resolve("sub").resolve("..").resolve("copied.jar");
        bridge.copyFromContainer("/opt/app.jar", unnormalizedDest);
        assertThat(Files.readAllLines(argsLog)).containsExactly(
                "cp",
                "sonarqube:/opt/app.jar",
                "-"
        );
        assertThat(Files.readString(unnormalizedDest, StandardCharsets.UTF_8)).isEqualTo("jar-bytes");

        Path leadingDashInWork = unnormalizedWorkDir.resolve("-evil.jar");
        bridge.copyFromContainer("/opt/app.jar", leadingDashInWork);
        assertThat(Files.readAllLines(argsLog)).containsExactly(
                "cp",
                "sonarqube:/opt/app.jar",
                "-"
        );
        assertThat(Files.readString(leadingDashInWork, StandardCharsets.UTF_8)).isEqualTo("jar-bytes");
    }

    @Test
    void rejectsNonRegularAndOversizedContainerTarEntriesWithoutCreatingHostLinksOrFiles(@TempDir Path tempDir)
            throws Exception {
        Path workDir = Files.createDirectory(tempDir.resolve("work"));
        Path canary = tempDir.resolve("canary-secret.txt");
        Files.writeString(canary, "TOP-SECRET-HOST-FILE", StandardCharsets.UTF_8);

        L10nAppProperties props = new L10nAppProperties();
        props.setWorkDir(workDir.toString());
        props.setSonarContainer("sonarqube");
        DockerContainerBridge bridge = new DockerContainerBridge(props, Duration.ofSeconds(5));

        List<byte[]> forbiddenArchives = List.of(
                TestTarArchives.nonRegularEntry("messages.js", (byte) '2', canary.toAbsolutePath().toString()),
                TestTarArchives.nonRegularEntry("messages.js", (byte) '2', "../canary-secret.txt"),
                TestTarArchives.nonRegularEntry("messages.js", (byte) '2', "\\\\evil.example\\share\\leak"),
                TestTarArchives.nonRegularEntry("messages.js", (byte) '2', "\\??\\UNC\\evil.example\\share\\leak"),
                TestTarArchives.paxRegularFile("messages.js", new byte[0], "linkpath=" + canary.toAbsolutePath()),
                TestTarArchives.nonRegularEntry("messages.js", (byte) '1', canary.toAbsolutePath().toString()),
                TestTarArchives.nonRegularEntry("messages.js", (byte) '6', ""),
                TestTarArchives.nonRegularEntry("messages.js", (byte) '3', ""),
                TestTarArchives.nonRegularEntry("messages.js", (byte) '4', ""),
                TestTarArchives.nonRegularEntry("messages.js", (byte) '5', ""),
                TestTarArchives.nonRegularEntry("././@LongLink", (byte) 'K', "target"),
                TestTarArchives.twoRegularFiles("a.js", new byte[]{1}, "b.js", new byte[]{2}),
                new byte[1024]
        );

        int idx = 0;
        for (byte[] archive : forbiddenArchives) {
            Path tarFile = tempDir.resolve("bad-" + (idx++) + ".tar");
            Files.write(tarFile, archive);
            props.setDockerBin(createTarStreamingStub(tempDir, "bad-tar-" + idx, tarFile, null).toString());

            Path dest = bridge.createWorkTempFile("sq-test-", ".tmp");
            assertThatThrownBy(() -> bridge.copyFromContainer("/opt/sonarqube/messages.js", dest, 1024))
                    .isInstanceOf(IOException.class);
            assertThat(Files.exists(dest, LinkOption.NOFOLLOW_LINKS))
                    .as("Temporary destination must be deleted on rejected tar entry #" + idx)
                    .isFalse();
            assertThat(Files.readString(canary, StandardCharsets.UTF_8)).isEqualTo("TOP-SECRET-HOST-FILE");
            try (var remaining = Files.list(workDir)) {
                assertThat(remaining).isEmpty();
            }
        }

        // PAX size & GNU long-name valid archives succeed; oversized archive fails during transfer and deletes dest
        Path paxOkTar = tempDir.resolve("pax-ok.tar");
        Files.write(paxOkTar, TestTarArchives.paxRegularFile("messages.js", "pax-body".getBytes(StandardCharsets.UTF_8), null));
        props.setDockerBin(createTarStreamingStub(tempDir, "pax-ok-docker", paxOkTar, null).toString());
        Path paxDest = bridge.createWorkTempFile("sq-pax-", ".js");
        bridge.copyFromContainer("/opt/sonarqube/messages.js", paxDest, 64);
        assertThat(Files.readString(paxDest, StandardCharsets.UTF_8)).isEqualTo("pax-body");
        Files.deleteIfExists(paxDest);

        Path gnuOkTar = tempDir.resolve("gnu-ok.tar");
        Files.write(gnuOkTar, TestTarArchives.gnuLongNameRegularFile("a/".repeat(70) + "messages.js",
                "gnu-body".getBytes(StandardCharsets.UTF_8)));
        props.setDockerBin(createTarStreamingStub(tempDir, "gnu-ok-docker", gnuOkTar, null).toString());
        Path gnuDest = bridge.createWorkTempFile("sq-gnu-", ".js");
        bridge.copyFromContainer("/opt/sonarqube/messages.js", gnuDest, 64);
        assertThat(Files.readString(gnuDest, StandardCharsets.UTF_8)).isEqualTo("gnu-body");
        Files.deleteIfExists(gnuDest);

        Path oversizedTar = tempDir.resolve("oversized.tar");
        Files.write(oversizedTar, TestTarArchives.singleRegularFile("big.js", "X".repeat(2048).getBytes(StandardCharsets.UTF_8)));
        props.setDockerBin(createTarStreamingStub(tempDir, "oversized-docker", oversizedTar, null).toString());
        Path overDest = bridge.createWorkTempFile("sq-over-", ".js");
        assertThatThrownBy(() -> bridge.copyFromContainer("/opt/sonarqube/big.js", overDest, 512))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(Files.exists(overDest, LinkOption.NOFOLLOW_LINKS)).isFalse();

        Path hugeHeaderTar = tempDir.resolve("huge-header.tar");
        Files.write(hugeHeaderTar, TestTarArchives.declaredSizeHeaderOnly("huge.jar", 512L * 1024 * 1024));
        props.setDockerBin(createTarStreamingStub(tempDir, "huge-hdr-docker", hugeHeaderTar, null).toString());
        Path hugeDest = bridge.createWorkTempFile("sq-huge-", ".jar");
        assertThatThrownBy(() -> bridge.copyFromContainer("/opt/sonarqube/huge.jar", hugeDest, 1024))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(Files.exists(hugeDest, LinkOption.NOFOLLOW_LINKS)).isFalse();
    }

    @Test
    void rejectsReparseDirectoryLinksOnWorkDirAndDestinationWithoutFollowingTarget(@TempDir Path tempDir)
            throws Exception {
        Path workDir = Files.createDirectory(tempDir.resolve("work"));
        Path outsideDir = Files.createDirectory(tempDir.resolve("outside-dir"));
        Path canaryInOutside = outsideDir.resolve("canary.txt");
        Files.writeString(canaryInOutside, "UNTOUCHED", StandardCharsets.UTF_8);

        // 1) work-dir itself or ancestor is a directory link / NTFS junction -> rejected on all OSes without privilege
        Path linkedWorkDir = tempDir.resolve("linked-work");
        createDirectoryLinkOrJunction(linkedWorkDir, outsideDir);

        L10nAppProperties badWorkProps = new L10nAppProperties();
        badWorkProps.setWorkDir(linkedWorkDir.toString());
        DockerContainerBridge badWorkBridge = new DockerContainerBridge(badWorkProps, Duration.ofSeconds(5));
        assertThatThrownBy(() -> badWorkBridge.createWorkTempFile("sq-", ".tmp"))
                .isInstanceOf(IOException.class);

        // 2) Pre-existing and post-copy destination replaced with directory junction / symlink -> rejected & removed, target preserved
        Path workReal = workDir.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path destLink1 = workDir.resolve("dest-link-pre");
        createDirectoryLinkOrJunction(destLink1, outsideDir);
        assertThatThrownBy(() -> DockerContainerBridge.verifyDestinationBeforeWrite(destLink1, workReal))
                .isInstanceOf(IOException.class);
        assertThat(Files.exists(destLink1, LinkOption.NOFOLLOW_LINKS)).isFalse();
        assertThat(Files.exists(canaryInOutside)).isTrue();

        Path destLink2 = workDir.resolve("dest-link-post");
        createDirectoryLinkOrJunction(destLink2, outsideDir);
        assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(destLink2, workReal, 1024))
                .isInstanceOf(IOException.class);
        assertThat(Files.exists(destLink2, LinkOption.NOFOLLOW_LINKS)).isFalse();
        assertThat(Files.readString(canaryInOutside, StandardCharsets.UTF_8)).isEqualTo("UNTOUCHED");

        // 3) Destination outside work-dir or exceeding maxBytes in post-copy check -> rejected without deleting outside files
        Path outsideFile = outsideDir.resolve("escaped.js");
        Files.writeString(outsideFile, "ok", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> DockerContainerBridge.verifyDestinationBeforeWrite(outsideFile, workReal))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("work-dir");
        assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(outsideFile, workReal, 1024))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("escaped work-dir");
        assertThat(Files.exists(outsideFile, LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(Files.readString(outsideFile, StandardCharsets.UTF_8)).isEqualTo("ok");

        Path missingParentDest = workDir.resolve("missing-sub").resolve("a.js");
        assertThatThrownBy(() -> DockerContainerBridge.verifyDestinationBeforeWrite(missingParentDest, workReal))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("work-dir");
        assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(missingParentDest, workReal, 1024))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("escaped work-dir");
        Path rootDest = workReal.getRoot();
        assertThatThrownBy(() -> DockerContainerBridge.verifyDestinationBeforeWrite(rootDest, workReal))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("work-dir");
        assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(rootDest, workReal, 1024))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("escaped work-dir");

        Path oversizedInsideWork = workDir.resolve("oversized-post.js");
        Files.writeString(oversizedInsideWork, "0123456789", StandardCharsets.UTF_8);
        assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(oversizedInsideWork, workReal, 4))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(Files.exists(oversizedInsideWork, LinkOption.NOFOLLOW_LINKS)).isFalse();
    }

    @Test
    void rejectsSwappedWorkDirOrAncestorJunctionWithoutFollowingOrDeletingOutsideFiles(@TempDir Path tempDir)
            throws Exception {
        // 1) Direct work-dir swapped after prepareVerifiedWorkDir to NTFS junction (Windows) or symlink (POSIX)
        Path swappableWork = Files.createDirectory(tempDir.resolve("swappable-work"));
        Path workReal = swappableWork.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path outsideDir = Files.createDirectory(tempDir.resolve("outside-secret"));
        Path outsideSecret = outsideDir.resolve("secret.js");
        Files.writeString(outsideSecret, "HOST-SECRET-DATA", StandardCharsets.UTF_8);

        Files.delete(swappableWork);
        createDirectoryLinkOrJunction(swappableWork, outsideDir);

        Path swappedDest = swappableWork.resolve("secret.js");
        assertThatThrownBy(() -> DockerContainerBridge.verifyDestinationBeforeWrite(swappedDest, workReal))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor must not be a link or non-directory");
        assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(swappedDest, workReal, 1024))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor must not be a link or non-directory");
        DockerContainerBridge.deleteDestIfParentStillVerified(swappedDest, workReal);
        assertThat(Files.exists(outsideSecret, LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(Files.readString(outsideSecret, StandardCharsets.UTF_8)).isEqualTo("HOST-SECRET-DATA");

        // 2) Grandparent ancestor swapped to junction/symlink pointing to an outside tree with matching child directory
        Path grandParent = Files.createDirectory(tempDir.resolve("gp"));
        Path nestedWork = Files.createDirectory(grandParent.resolve("work"));
        Path nestedWorkReal = nestedWork.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path outsideTree = Files.createDirectory(tempDir.resolve("outside-tree"));
        Path outsideNestedWork = Files.createDirectory(outsideTree.resolve("work"));
        Path outsideNestedSecret = outsideNestedWork.resolve("nested.js");
        Files.writeString(outsideNestedSecret, "NESTED-SECRET", StandardCharsets.UTF_8);

        Files.delete(nestedWork);
        Files.delete(grandParent);
        createDirectoryLinkOrJunction(grandParent, outsideTree);

        Path swappedNestedDest = nestedWork.resolve("nested.js");
        assertThatThrownBy(() -> DockerContainerBridge.verifyDestinationBeforeWrite(swappedNestedDest, nestedWorkReal))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor must not be a link or non-directory");
        assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(swappedNestedDest, nestedWorkReal, 1024))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("ancestor must not be a link or non-directory");
        DockerContainerBridge.deleteDestIfParentStillVerified(swappedNestedDest, nestedWorkReal);
        assertThat(Files.readString(outsideNestedSecret, StandardCharsets.UTF_8)).isEqualTo("NESTED-SECRET");

        // 3) ContainerBridge.deleteWorkTempFile contract: deletes real work-dir files, refuses swapped/outside/missing/null paths
        Path realWork = Files.createDirectory(tempDir.resolve("real-delete-work"));
        L10nAppProperties deleteProps = new L10nAppProperties();
        deleteProps.setWorkDir(realWork.toString());
        DockerContainerBridge deleteBridge = new DockerContainerBridge(deleteProps, Duration.ofSeconds(5));

        Path validTemp = deleteBridge.createWorkTempFile("sq-del-", ".tmp");
        assertThat(Files.exists(validTemp, LinkOption.NOFOLLOW_LINKS)).isTrue();
        deleteBridge.deleteWorkTempFile(validTemp);
        assertThat(Files.exists(validTemp, LinkOption.NOFOLLOW_LINKS)).isFalse();
        deleteBridge.deleteWorkTempFile(validTemp); // already deleted -> no-op
        deleteBridge.deleteWorkTempFile(null);
        deleteBridge.deleteWorkTempFile(outsideSecret);
        deleteBridge.deleteWorkTempFile(Path.of("CON"));
        assertThat(Files.exists(outsideSecret, LinkOption.NOFOLLOW_LINKS)).isTrue();

        Path junctionDeleteWork = Files.createDirectory(tempDir.resolve("junction-delete-work"));
        deleteProps.setWorkDir(junctionDeleteWork.toString());
        Path victimPathInWork = deleteBridge.createWorkTempFile("sq-vic-", ".js");
        Path victimOutside = outsideDir.resolve(victimPathInWork.getFileName());
        Files.writeString(victimOutside, "PRESERVE-ME", StandardCharsets.UTF_8);
        Files.delete(victimPathInWork);
        Files.delete(junctionDeleteWork);
        deleteBridge.deleteWorkTempFile(victimPathInWork); // missing work-dir -> no-op without recreating
        assertThat(Files.exists(junctionDeleteWork, LinkOption.NOFOLLOW_LINKS)).isFalse();

        createDirectoryLinkOrJunction(junctionDeleteWork, outsideDir);
        deleteBridge.deleteWorkTempFile(victimPathInWork); // swapped work-dir junction -> must preserve outside victim
        assertThat(Files.exists(victimOutside, LinkOption.NOFOLLOW_LINKS)).isTrue();
        assertThat(Files.readString(victimOutside, StandardCharsets.UTF_8)).isEqualTo("PRESERVE-ME");
    }

    @Test
    void abortsDelayedDockerCpImmediatelyOnCorruptHeaderAndPreservesStderrOnCleanEmptyEof(@TempDir Path tempDir)
            throws Exception {
        Path workDir = Files.createDirectory(tempDir.resolve("work"));
        byte[] badChecksumTar = TestTarArchives.singleRegularFile("ok.js", "hello".getBytes(StandardCharsets.UTF_8));
        badChecksumTar[0] ^= 0x01;
        Path badTarFile = tempDir.resolve("bad-checksum.tar");
        Files.write(badTarFile, badChecksumTar);

        Path delayedCorruptBin = createStubBin(
                tempDir,
                "delayed-corrupt-docker",
                "@type \"" + badTarFile.toAbsolutePath() + "\"\r\n@ping -n 6 127.0.0.1 >nul\r\n",
                "#!/bin/sh\ncat '" + badTarFile.toAbsolutePath() + "'\nsleep 5\n"
        );
        L10nAppProperties props = new L10nAppProperties();
        props.setWorkDir(workDir.toString());
        props.setSonarContainer("sonarqube");
        props.setDockerBin(delayedCorruptBin.toString());

        DockerContainerBridge bridge = new DockerContainerBridge(props, Duration.ofMillis(2000));
        Path dest1 = bridge.createWorkTempFile("sq-corrupt-", ".js");
        long startNs = System.nanoTime();
        assertThatThrownBy(() -> bridge.copyFromContainer("/opt/sonarqube/ok.js", dest1, 1024))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("checksum");
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        assertThat(elapsedMs)
                .as("Corrupt tar header must abort stalled docker cp immediately instead of waiting for command timeout")
                .isLessThan(1500L);
        assertThat(Files.exists(dest1, LinkOption.NOFOLLOW_LINKS)).isFalse();

        // Clean 0-byte EOF with non-zero exit must still surface docker cp stderr error
        Path stderrFailBin = createStubBin(
                tempDir,
                "cp-stderr-docker",
                "@echo Error response from daemon: No such container: sonarqube 1>&2\r\n@exit /b 1\r\n",
                "#!/bin/sh\necho 'Error response from daemon: No such container: sonarqube' >&2\nexit 1\n"
        );
        props.setDockerBin(stderrFailBin.toString());
        Path dest2 = bridge.createWorkTempFile("sq-stderr-", ".js");
        assertThatThrownBy(() -> bridge.copyFromContainer("/opt/sonarqube/ok.js", dest2, 1024))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("docker cp failed")
                .hasMessageContaining("No such container: sonarqube");
        assertThat(Files.exists(dest2, LinkOption.NOFOLLOW_LINKS)).isFalse();
    }

    @Test
    void rejectsHostFileSymlinksAndPosixFifoInPostCopyCheck(@TempDir Path tempDir) throws Exception {
        Path workDir = Files.createDirectory(tempDir.resolve("work"));
        Path workReal = workDir.toRealPath(LinkOption.NOFOLLOW_LINKS);
        Path canary = tempDir.resolve("canary-host.txt");
        Files.writeString(canary, "SENSITIVE", StandardCharsets.UTF_8);

        Path absLink = workDir.resolve("abs-link.js");
        try {
            Files.createSymbolicLink(absLink, canary.toAbsolutePath());
        } catch (FileSystemException | UnsupportedOperationException ex) {
            if (isWindows()) {
                Assumptions.abort("Windows file symbolic link requires Developer Mode or SeCreateSymbolicLinkPrivilege: "
                        + ex.getMessage());
                return;
            }
            throw ex;
        }

        assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(absLink, workReal, 1024))
                .isInstanceOf(IOException.class);
        assertThat(Files.exists(absLink, LinkOption.NOFOLLOW_LINKS)).isFalse();
        assertThat(Files.readString(canary, StandardCharsets.UTF_8)).isEqualTo("SENSITIVE");

        Path relLink = workDir.resolve("rel-link.js");
        Files.createSymbolicLink(relLink, Path.of("../canary-host.txt"));
        assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(relLink, workReal, 1024))
                .isInstanceOf(IOException.class);
        assertThat(Files.exists(relLink, LinkOption.NOFOLLOW_LINKS)).isFalse();
        assertThat(Files.readString(canary, StandardCharsets.UTF_8)).isEqualTo("SENSITIVE");

        if (!isWindows()) {
            Path fifo = workDir.resolve("pipe.js");
            int rc = new ProcessBuilder("mkfifo", fifo.toString()).start().waitFor();
            assertThat(rc).isZero();
            assertThatThrownBy(() -> DockerContainerBridge.verifyCopiedRegularFile(fifo, workReal, 1024))
                    .isInstanceOf(IOException.class);
            assertThat(Files.exists(fifo, LinkOption.NOFOLLOW_LINKS)).isFalse();
        }
    }

    static Path createTarStreamingStub(Path tempDir, String name, Path tarFile, Path argsLog)
            throws IOException {
        String winArgs = argsLog == null ? "" : "@echo %1>\"" + argsLog + "\"\r\n"
                + "@echo %2>>\"" + argsLog + "\"\r\n"
                + "@echo %3>>\"" + argsLog + "\"\r\n";
        String winBody = winArgs + "@type \"" + tarFile.toAbsolutePath() + "\"\r\n";
        String unixArgs = argsLog == null ? "" : "printf '%s\\n%s\\n%s\\n' \"$1\" \"$2\" \"$3\" > '" + argsLog + "'\n";
        String unixBody = "#!/bin/sh\n" + unixArgs + "cat '" + tarFile.toAbsolutePath() + "'\n";
        return createStubBin(tempDir, name, winBody, unixBody);
    }

    static void createDirectoryLinkOrJunction(Path link, Path targetDir) throws Exception {
        if (isWindows()) {
            Process p = new ProcessBuilder("cmd.exe", "/c", "mklink", "/J",
                    link.toAbsolutePath().toString(), targetDir.toAbsolutePath().toString())
                    .redirectErrorStream(true)
                    .start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (p.waitFor() != 0) {
                throw new IOException("mklink /J failed: " + out);
            }
        } else {
            Files.createSymbolicLink(link, targetDir.toAbsolutePath());
        }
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

    private static void writeAtomicHoldPs1(Path ps1, int sleepSeconds) throws IOException {
        Files.writeString(
                ps1,
                "$tmp = \"$($args[0]).tmp\"\r\n"
                        + "[System.IO.File]::WriteAllText($tmp, \"$PID\")\r\n"
                        + "Move-Item -LiteralPath $tmp -Destination $args[0] -Force\r\n"
                        + "Start-Sleep -Seconds " + sleepSeconds + "\r\n"
        );
    }

    private static String windowsWaitForFile(Path target, String labelSuffix) {
        return "@set /a _w" + labelSuffix + "=0\r\n"
                + ":wait_" + labelSuffix + "\r\n"
                + "@if exist \"" + target + "\" goto ready_" + labelSuffix + "\r\n"
                + "@set /a _w" + labelSuffix + "+=1\r\n"
                + "@if %_w" + labelSuffix + "% GEQ 60 goto ready_" + labelSuffix + "\r\n"
                + "@pathping -n -q 1 -p 50 127.0.0.1 >nul\r\n"
                + "@goto wait_" + labelSuffix + "\r\n"
                + ":ready_" + labelSuffix + "\r\n";
    }

    private static void assertPidAlive(Path pidFile) throws Exception {
        long pid = waitForPidFile(pidFile, 1000);
        assertThat(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false))
                .as("Detached pipe holder PID %s should still be alive when exec returns", pid)
                .isTrue();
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

    public static final class GrandchildSpawner {
        private GrandchildSpawner() {
        }

        public static void main(String[] args) throws Exception {
            Path pidFile = Path.of(args[0]);
            Process gc = new ProcessBuilder("ping.exe", "-n", "30", "127.0.0.1").start();
            Path tmp = Path.of(args[0] + ".tmp");
            Files.writeString(tmp, Long.toString(gc.pid()), StandardCharsets.UTF_8);
            Files.move(tmp, pidFile, StandardCopyOption.REPLACE_EXISTING);
            if (args.length > 1 && !args[1].isEmpty()) {
                System.out.println(args[1]);
                System.out.flush();
            }
            Thread.sleep(8_000L);
        }
    }

    @Test
    void terminatesDescendantProcessTreeAndReaderOnTimeoutAndOverflow(@TempDir Path tempDir) throws Exception {
        String javaExe = ProcessHandle.current().info().command().orElse("java");
        String testClassesCp = Path.of(
                DockerContainerBridgeTest.class.getProtectionDomain().getCodeSource().getLocation().toURI()
        ).toAbsolutePath().toString();
        String spawnerClass = GrandchildSpawner.class.getName();

        Path pid1 = tempDir.resolve("desc-timeout.pid");
        Path pid2 = tempDir.resolve("desc-overflow.pid");

        try {
            Path timeoutBin = createStubBin(
                    tempDir,
                    "desc-timeout-docker",
                    "@\"" + javaExe + "\" -Xms16m -Xmx32m -XX:TieredStopAtLevel=1 -cp \"" + testClassesCp
                            + "\" " + spawnerClass + " \"" + pid1 + "\"\r\n",
                    "#!/bin/sh\nsleep 8 &\necho $! > '" + pid1 + ".tmp' && mv '" + pid1 + ".tmp' '" + pid1
                            + "'\nwait\n"
            );
            L10nAppProperties props = new L10nAppProperties();
            props.setDockerBin(timeoutBin.toString());
            props.setSonarContainer("sonarqube");

            Duration timeout = isWindows() ? Duration.ofMillis(2000) : Duration.ofMillis(500);
            long maxTimeoutElapsed = isWindows() ? 5500L : 2000L;
            DockerContainerBridge shortTimeoutBridge = new DockerContainerBridge(
                    props, timeout, 1024, Duration.ofMillis(300));
            long start1 = System.nanoTime();
            assertThatThrownBy(() -> shortTimeoutBridge.exec("sleep"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("timed out");
            long elapsed1 = (System.nanoTime() - start1) / 1_000_000L;
            assertThat(elapsed1).isLessThan(maxTimeoutElapsed);
            assertPidTerminated(pid1);
            assertNoLiveReaderThreads();

            String big = "Z".repeat(128);
            Path overflowBin = createStubBin(
                    tempDir,
                    "desc-overflow-docker",
                    "@\"" + javaExe + "\" -Xms16m -Xmx32m -XX:TieredStopAtLevel=1 -cp \"" + testClassesCp
                            + "\" " + spawnerClass + " \"" + pid2 + "\" \"" + big + "\"\r\n",
                    "#!/bin/sh\nsleep 8 &\necho $! > '" + pid2 + ".tmp' && mv '" + pid2 + ".tmp' '" + pid2
                            + "'\nprintf '%s\\n' '" + big + "'\nwait\n"
            );
            props.setDockerBin(overflowBin.toString());

            DockerContainerBridge overflowBridge = new DockerContainerBridge(
                    props, Duration.ofSeconds(5), 64, Duration.ofMillis(300));
            long start2 = System.nanoTime();
            assertThatThrownBy(() -> overflowBridge.exec("cat large"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("exceeded maximum allowed bytes");
            long elapsed2 = (System.nanoTime() - start2) / 1_000_000L;
            assertThat(elapsed2).isLessThan(isWindows() ? 4500L : 2500L);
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
        writeAtomicHoldPs1(holdPs1, 8);

        Path pidA = tempDir.resolve("grandchild-a.pid");
        Path leakingBin = createStubBin(
                tempDir,
                "leaking-docker",
                "@start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pidA + "\"\r\n"
                        + windowsWaitForFile(pidA, "ga")
                        + "@echo partial-out\r\n"
                        + "@exit /b 0\r\n",
                "#!/bin/sh\nsleep 8 &\necho $! > '" + pidA + ".tmp' && mv '" + pidA + ".tmp' '" + pidA
                        + "'\necho partial-out\nexit 0\n"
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
            assertThat(elapsedMs1).isLessThan(isWindows() ? 4500L : 2500L);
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
                    "$tmp = \"$($args[0]).tmp\"\r\n"
                            + "[System.IO.File]::WriteAllText($tmp, \"$PID\")\r\n"
                            + "Move-Item -LiteralPath $tmp -Destination $args[0] -Force\r\n"
                            + "for($i=0;$i -lt 40 -and !(Test-Path $args[1]);$i++){Start-Sleep -Milliseconds 50}\r\n"
                            + "Start-Sleep -Milliseconds 100\r\n"
                            + "Write-Output '" + big + "'\r\n"
                            + "Start-Sleep -Seconds 8\r\n"
            );
            Path pidB = tempDir.resolve("grandchild-b.pid");
            Path doneB = tempDir.resolve("child-b.done");
            Path postExitOverflowBin = createStubBin(
                    tempDir,
                    "post-exit-overflow-docker",
                    "@start /b powershell -NoProfile -File \"" + overflowPs1 + "\" \"" + pidB + "\" \"" + doneB + "\"\r\n"
                            + windowsWaitForFile(pidB, "gb")
                            + "@echo ok\r\n"
                            + "@echo done > \"" + doneB + "\"\r\n"
                            + "@exit /b 0\r\n",
                    "#!/bin/sh\n"
                            + "sh -c 'while [ ! -f \"$1\" ]; do sleep 0.05; done; sleep 0.1; printf \"%s\\n\" \"$2\"; exec sleep 8' _ '"
                            + doneB + "' '" + big + "' &\n"
                            + "echo $! > '" + pidB + ".tmp' && mv '" + pidB + ".tmp' '" + pidB + "'\n"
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
            assertThat(elapsedMs2).isLessThan(isWindows() ? 4500L : 3000L);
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
        writeAtomicHoldPs1(holdPs1, 8);

        Path pid1 = tempDir.resolve("escaped-1.pid");
        Path pid2 = tempDir.resolve("escaped-2.pid");
        Path pid3 = tempDir.resolve("escaped-3.pid");

        try {
            Path escapedJoinBin = createStubBin(
                    tempDir,
                    "escaped-join-docker",
                    "@cmd.exe /c start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pid1 + "\"\r\n"
                            + windowsWaitForFile(pid1, "e1")
                            + "@echo hi\r\n"
                            + "@exit /b 0\r\n",
                    "#!/bin/sh\nsh -c 'sleep 8 & p=$!; echo $p > \"$1.tmp\" && mv \"$1.tmp\" \"$1\"' _ '"
                            + pid1 + "'\necho hi\nexit 0\n"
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
            assertThat(elapsed1).isLessThan(isWindows() ? 4500L : 2500L);
            assertPidAlive(pid1);
            killAndWaitPidFile(pid1);
            assertPidTerminated(pid1);

            Path escapedTimeoutBin = createStubBin(
                    tempDir,
                    "escaped-timeout-docker",
                    "@cmd.exe /c start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pid2 + "\"\r\n"
                            + windowsWaitForFile(pid2, "e2")
                            + "@ping -n 10 127.0.0.1 >nul\r\n",
                    "#!/bin/sh\nsh -c 'sleep 8 & p=$!; echo $p > \"$1.tmp\" && mv \"$1.tmp\" \"$1\"' _ '"
                            + pid2 + "'\nsleep 8\n"
            );
            props.setDockerBin(escapedTimeoutBin.toString());

            Duration escapedTimeout = isWindows() ? Duration.ofMillis(2000) : Duration.ofMillis(500);
            long maxTimeoutElapsed = isWindows() ? 5500L : 2000L;
            DockerContainerBridge shortTimeoutBridge = new DockerContainerBridge(
                    props, escapedTimeout, 1024, Duration.ofMillis(300));
            long start2 = System.nanoTime();
            assertThatThrownBy(() -> shortTimeoutBridge.exec("ok"))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("timed out");
            long elapsed2 = (System.nanoTime() - start2) / 1_000_000L;
            assertThat(elapsed2).isLessThan(maxTimeoutElapsed);
            assertPidAlive(pid2);
            killAndWaitPidFile(pid2);
            assertPidTerminated(pid2);

            Path escapedInterruptBin = createStubBin(
                    tempDir,
                    "escaped-interrupt-docker",
                    "@cmd.exe /c start /b powershell -NoProfile -File \"" + holdPs1 + "\" \"" + pid3 + "\"\r\n"
                            + windowsWaitForFile(pid3, "e3")
                            + "@ping -n 10 127.0.0.1 >nul\r\n",
                    "#!/bin/sh\nsh -c 'sleep 8 & p=$!; echo $p > \"$1.tmp\" && mv \"$1.tmp\" \"$1\"' _ '"
                            + pid3 + "'\nsleep 8\n"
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
            assertPidAlive(pid3);
            killAndWaitPidFile(pid3);
            assertPidTerminated(pid3);
        } finally {
            killAndWaitPidFile(pid1);
            killAndWaitPidFile(pid2);
            killAndWaitPidFile(pid3);
            assertNoLiveReaderThreads();
        }
    }
}
