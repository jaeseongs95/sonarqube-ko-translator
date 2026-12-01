package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class DockerContainerBridge implements ContainerBridge {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);
    private static final Pattern CONTAINER_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$");

    private final L10nAppProperties props;
    private final Duration commandTimeout;

    @Autowired
    public DockerContainerBridge(L10nAppProperties props) {
        this(props, DEFAULT_TIMEOUT);
    }

    DockerContainerBridge(L10nAppProperties props, Duration commandTimeout) {
        this.props = props;
        this.commandTimeout = commandTimeout == null ? DEFAULT_TIMEOUT : commandTimeout;
    }

    @Override
    public Path createWorkTempFile(String prefix, String suffix) throws IOException {
        Path workDir = Path.of(props.getWorkDir());
        Files.createDirectories(workDir);
        return Files.createTempFile(workDir, prefix, suffix);
    }

    public String resolveDockerBin() {
        Path p = Path.of(props.getDockerBin());
        if (!p.isAbsolute()) {
            throw new IllegalArgumentException("docker-bin must be an absolute path: " + p);
        }
        return p.normalize().toString();
    }

    public String resolveContainerName() {
        return validateContainerName(props.getSonarContainer());
    }

    static String validateContainerName(String name) {
        if (name == null || !CONTAINER_NAME_PATTERN.matcher(name).matches()) {
            throw new IllegalArgumentException("Invalid sonar-container name");
        }
        return name;
    }

    static String validateContainerPath(String containerPath) {
        if (containerPath == null || !containerPath.startsWith("/")) {
            throw new IllegalArgumentException("Container path must start with '/'");
        }
        for (int i = 0; i < containerPath.length(); i++) {
            if (Character.isISOControl(containerPath.charAt(i))) {
                throw new IllegalArgumentException("Container path contains control characters");
            }
        }
        for (String seg : containerPath.split("/")) {
            if ("..".equals(seg)) {
                throw new IllegalArgumentException("Container path must not contain '..'");
            }
        }
        return containerPath;
    }

    @Override
    public String exec(String shellCmd) throws IOException, InterruptedException {
        if (shellCmd == null || shellCmd.isBlank()) {
            throw new IllegalArgumentException("shellCmd must not be blank");
        }
        return runDocker("docker exec failed", resolveDockerBin(), "exec", resolveContainerName(), "sh", "-c", shellCmd);
    }

    @Override
    public void copyFromContainer(String containerPath, Path dest) throws IOException, InterruptedException {
        String safePath = validateContainerPath(containerPath);
        runDocker("docker cp failed", resolveDockerBin(), "cp", resolveContainerName() + ":" + safePath, dest.toString());
    }

    private String runDocker(String failurePrefix, String... command) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        StringBuilder outBuf = new StringBuilder();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (InputStream is = p.getInputStream()) {
                outBuf.append(new String(is.readAllBytes(), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // Stream closed when process terminates
            }
        });
        boolean finished = p.waitFor(commandTimeout.toMillis(), TimeUnit.MILLISECONDS);
        if (!finished) {
            p.destroyForcibly();
            reader.join(1000);
            throw new IllegalStateException(failurePrefix + ": timed out after " + commandTimeout.toSeconds() + "s");
        }
        reader.join(2000);
        String out = outBuf.toString();
        if (p.exitValue() != 0) {
            throw new IllegalStateException(failurePrefix + ": " + out);
        }
        return out;
    }
}
