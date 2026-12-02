package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class DockerContainerBridge implements ContainerBridge {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);
    static final Duration DEFAULT_READER_JOIN_TIMEOUT = Duration.ofSeconds(2);
    static final int DEFAULT_MAX_OUTPUT_BYTES = 16 * 1024 * 1024;
    static final String READER_THREAD_NAME = "docker-stdout-reader";
    private static final Pattern CONTAINER_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$");

    private final L10nAppProperties props;
    private final Duration commandTimeout;
    private final int maxOutputBytes;
    private final Duration readerJoinTimeout;

    @Autowired
    public DockerContainerBridge(L10nAppProperties props) {
        this(props, DEFAULT_TIMEOUT, DEFAULT_MAX_OUTPUT_BYTES, DEFAULT_READER_JOIN_TIMEOUT);
    }

    DockerContainerBridge(L10nAppProperties props, Duration commandTimeout) {
        this(props, commandTimeout, DEFAULT_MAX_OUTPUT_BYTES, DEFAULT_READER_JOIN_TIMEOUT);
    }

    DockerContainerBridge(L10nAppProperties props, Duration commandTimeout, int maxOutputBytes) {
        this(props, commandTimeout, maxOutputBytes, DEFAULT_READER_JOIN_TIMEOUT);
    }

    DockerContainerBridge(
            L10nAppProperties props,
            Duration commandTimeout,
            int maxOutputBytes,
            Duration readerJoinTimeout
    ) {
        if (maxOutputBytes <= 0) {
            throw new IllegalArgumentException("maxOutputBytes must be positive: " + maxOutputBytes);
        }
        this.props = props;
        this.commandTimeout = commandTimeout == null ? DEFAULT_TIMEOUT : commandTimeout;
        this.maxOutputBytes = maxOutputBytes;
        this.readerJoinTimeout = readerJoinTimeout == null ? DEFAULT_READER_JOIN_TIMEOUT : readerJoinTimeout;
    }

    @Override
    public Path createWorkTempFile(String prefix, String suffix) throws IOException {
        Path workDir = Path.of(props.getWorkDir());
        Files.createDirectories(workDir);
        return Files.createTempFile(workDir, prefix, suffix);
    }

    public String resolveDockerBin() {
        String raw = props.getDockerBin();
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("docker-bin must not be blank");
        }
        String trimmed = raw.trim();
        if (hasUncOrDevicePrefix(trimmed)) {
            throw new IllegalArgumentException("docker-bin must not be a UNC or device path: " + trimmed);
        }
        return validateNormalizedBinPath(Path.of(trimmed).normalize());
    }

    static String validateNormalizedBinPath(Path normalized) {
        if (!normalized.isAbsolute()) {
            throw new IllegalArgumentException("docker-bin must be an absolute path: " + normalized);
        }
        Path root = normalized.getRoot();
        if (root != null && root.toString().startsWith("\\\\")) {
            throw new IllegalArgumentException("docker-bin must not be a UNC or device path: " + normalized);
        }
        return normalized.toString();
    }

    private static boolean hasUncOrDevicePrefix(String path) {
        if (path.length() < 2) {
            return false;
        }
        char c0 = path.charAt(0);
        char c1 = path.charAt(1);
        return (c0 == '\\' || c0 == '/') && (c1 == '\\' || c1 == '/');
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

    private static void destroyProcessTree(Process process) {
        process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private String runDocker(String failurePrefix, String... command) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        InputStream stdout = p.getInputStream();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicBoolean outputExceeded = new AtomicBoolean(false);
        AtomicReference<byte[]> outBytes = new AtomicReference<>(new byte[0]);
        Thread reader = Thread.ofPlatform().daemon(true).name(READER_THREAD_NAME).start(() -> {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[(int) Math.min(8192L, (long) maxOutputBytes + 1L)];
            long total = 0L;
            try (InputStream is = stdout) {
                int n;
                while (!cancelled.get() && (n = is.read(buf)) != -1) {
                    total += n;
                    if (total > maxOutputBytes) {
                        outputExceeded.set(true);
                        destroyProcessTree(p);
                        break;
                    }
                    baos.write(buf, 0, n);
                }
            } catch (IOException ignored) {
                // Stream closed when process terminates or is forcibly stopped
            } finally {
                outBytes.set(baos.toByteArray());
            }
        });
        long joinTimeoutMs = Math.max(1L, readerJoinTimeout.toMillis());
        try {
            boolean finished = p.waitFor(commandTimeout.toMillis(), TimeUnit.MILLISECONDS);
            boolean readerTimedOut = false;
            if (!finished) {
                cancelled.set(true);
                destroyProcessTree(p);
                reader.interrupt();
                reader.join(500);
            } else {
                reader.join(joinTimeoutMs);
                readerTimedOut = reader.isAlive();
                if (readerTimedOut) {
                    cancelled.set(true);
                    destroyProcessTree(p);
                    reader.interrupt();
                    reader.join(500);
                }
            }
            if (outputExceeded.get()) {
                throw new IllegalStateException(
                        failurePrefix + ": output exceeded maximum allowed bytes (" + maxOutputBytes + ")");
            }
            if (!finished) {
                throw new IllegalStateException(
                        failurePrefix + ": timed out after " + commandTimeout.toSeconds() + "s");
            }
            if (readerTimedOut) {
                throw new IllegalStateException(
                        failurePrefix + ": output stream did not close within " + joinTimeoutMs + "ms");
            }
            String out = new String(outBytes.get(), StandardCharsets.UTF_8);
            if (p.exitValue() != 0) {
                throw new IllegalStateException(failurePrefix + ": " + out);
            }
            return out;
        } finally {
            cancelled.set(true);
            destroyProcessTree(p);
            reader.interrupt();
        }
    }
}
