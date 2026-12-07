package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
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
    static final int MAX_STDERR_BYTES = 64 * 1024;
    static final String READER_THREAD_NAME = "docker-stdout-reader";
    static final String CP_STDERR_THREAD_NAME = "docker-cp-stderr";
    private static final Pattern CONTAINER_NAME_PATTERN = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$");
    private static final Pattern WINDOWS_RESERVED_DEVICE_NAME = Pattern.compile(
            "^(?:CON|PRN|AUX|NUL|COM[1-9\\u00B9\\u00B2\\u00B3]|LPT[1-9\\u00B9\\u00B2\\u00B3])$",
            Pattern.CASE_INSENSITIVE
    );

    @FunctionalInterface
    private interface StdoutConsumer {
        void consume(InputStream stdout, AtomicBoolean cancelled, Runnable abortProcess) throws IOException;
    }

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
        Path workDirReal = prepareVerifiedWorkDir();
        return Files.createTempFile(workDirReal, prefix, suffix).toAbsolutePath().normalize();
    }

    @Override
    public void deleteWorkTempFile(Path tempFile) {
        if (tempFile == null) {
            return;
        }
        try {
            Path safeDest = validateDestinationPath(tempFile);
            Path workDirReal = resolveExistingVerifiedWorkDir();
            deleteDestIfParentStillVerified(safeDest, workDirReal);
        } catch (IllegalArgumentException | IOException ignored) {
            // Refuse to delete through a missing, swapped, or unverified work-dir ancestor chain
        }
    }

    Path resolveWorkDir() {
        String trimmed = validateRawHostPath(props.getWorkDir(), "work-dir");
        return validateNormalizedHostPath(Path.of(trimmed).toAbsolutePath().normalize(), "work-dir");
    }

    Path prepareVerifiedWorkDir() throws IOException {
        Path workDir = resolveWorkDir();
        verifyDirectoryAncestorsNoFollow(workDir, true);
        Files.createDirectories(workDir);
        verifyDirectoryAncestorsNoFollow(workDir, false);
        return workDir.toRealPath(LinkOption.NOFOLLOW_LINKS);
    }

    private Path resolveExistingVerifiedWorkDir() throws IOException {
        Path workDir = resolveWorkDir();
        verifyDirectoryAncestorsNoFollow(workDir, false);
        return workDir.toRealPath(LinkOption.NOFOLLOW_LINKS);
    }

    private static void verifyDirectoryAncestorsNoFollow(Path targetDir, boolean allowMissing) throws IOException {
        Path cursor = targetDir.getRoot();
        for (Path segment : targetDir) {
            cursor = cursor.resolve(segment);
            BasicFileAttributes attrs;
            try {
                attrs = Files.readAttributes(cursor, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException ex) {
                if (allowMissing) {
                    break;
                }
                throw ex;
            }
            if (!attrs.isDirectory() || attrs.isSymbolicLink() || attrs.isOther()) {
                throw new IOException("work-dir ancestor must not be a link or non-directory: " + cursor);
            }
        }
    }

    private static void verifyParentMatchesWorkDir(Path safeDest, Path workDirReal, boolean illegalArgOnEscape)
            throws IOException {
        Path parent = safeDest.getParent();
        if (parent == null) {
            throw parentMismatchException(safeDest, illegalArgOnEscape);
        }
        try {
            verifyDirectoryAncestorsNoFollow(parent, false);
        } catch (NoSuchFileException ignored) {
            throw parentMismatchException(safeDest, illegalArgOnEscape);
        }
        if (!parent.toRealPath(LinkOption.NOFOLLOW_LINKS).equals(workDirReal)) {
            throw parentMismatchException(safeDest, illegalArgOnEscape);
        }
    }

    private static IOException parentMismatchException(Path safeDest, boolean illegalArgOnEscape) {
        if (illegalArgOnEscape) {
            throw new IllegalArgumentException("dest must reside directly inside work-dir: " + safeDest);
        }
        return new IOException("Copied destination escaped work-dir: " + safeDest);
    }

    static Path validateDestinationPath(Path dest) {
        if (dest == null) {
            throw new IllegalArgumentException("dest must not be null");
        }
        validateRawHostPath(dest.toString(), "dest");
        return validateNormalizedHostPath(dest.toAbsolutePath().normalize(), "dest");
    }

    static void verifyDestinationBeforeWrite(Path safeDest, Path workDirReal) throws IOException {
        verifyParentMatchesWorkDir(safeDest, workDirReal, true);
        BasicFileAttributes existing;
        try {
            existing = Files.readAttributes(safeDest, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException ignored) {
            return;
        }
        if (!existing.isRegularFile() || existing.isSymbolicLink() || existing.isOther()) {
            Files.deleteIfExists(safeDest);
            throw new IOException("Refusing non-regular destination path: " + safeDest);
        }
    }

    static void verifyCopiedRegularFile(Path safeDest, Path workDirReal, long maxBytes) throws IOException {
        verifyParentMatchesWorkDir(safeDest, workDirReal, false);
        BasicFileAttributes attrs = Files.readAttributes(safeDest, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || attrs.isSymbolicLink() || attrs.isOther()) {
            Files.deleteIfExists(safeDest);
            throw new IOException("Copied destination is not a regular file: " + safeDest);
        }
        if (attrs.size() > maxBytes) {
            Files.deleteIfExists(safeDest);
            throw new IOException("Container file exceeds maximum allowed bytes: " + maxBytes);
        }
    }

    static void deleteDestIfParentStillVerified(Path safeDest, Path workDirReal) {
        try {
            verifyParentMatchesWorkDir(safeDest, workDirReal, false);
            Files.deleteIfExists(safeDest);
        } catch (IOException ignored) {
            // Refuse to delete through a swapped or unverified parent directory
        }
    }

    public String resolveDockerBin() {
        String trimmed = validateRawHostPath(props.getDockerBin(), "docker-bin");
        return validateNormalizedBinPath(Path.of(trimmed).normalize());
    }

    static String validateNormalizedBinPath(Path normalized) {
        return validateNormalizedHostPath(normalized, "docker-bin").toString();
    }

    private static String validateRawHostPath(String raw, String label) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        String trimmed = raw.trim();
        if (hasControlChars(trimmed)) {
            throw new IllegalArgumentException(label + " must not contain control characters");
        }
        if (hasUncOrDevicePrefix(trimmed)) {
            throw new IllegalArgumentException(label + " must not be a UNC or device path: " + trimmed);
        }
        if (isDriveRelativeWindowsPath(trimmed)) {
            throw new IllegalArgumentException(label + " must not be a drive-relative Windows path: " + trimmed);
        }
        if (hasReservedWindowsDeviceSegment(trimmed)) {
            throw new IllegalArgumentException(label + " must not contain a Windows reserved device name: " + trimmed);
        }
        return trimmed;
    }

    private static Path validateNormalizedHostPath(Path normalized, String label) {
        if (!normalized.isAbsolute()) {
            throw new IllegalArgumentException(label + " must be an absolute path: " + normalized);
        }
        Path root = normalized.getRoot();
        if (root != null && root.toString().startsWith("\\\\")) {
            throw new IllegalArgumentException(label + " must not be a UNC or device path: " + normalized);
        }
        if (hasReservedWindowsDeviceSegment(normalized.toString())) {
            throw new IllegalArgumentException(label + " must not contain a Windows reserved device name: " + normalized);
        }
        return normalized;
    }

    private static boolean hasControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDriveRelativeWindowsPath(String path) {
        return path.length() >= 2
                && Character.isLetter(path.charAt(0))
                && path.charAt(1) == ':'
                && (path.length() == 2 || (path.charAt(2) != '\\' && path.charAt(2) != '/'));
    }

    private static boolean hasReservedWindowsDeviceSegment(String raw) {
        for (String seg : raw.split("[\\\\/]")) {
            if (isWindowsReservedDeviceName(seg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isWindowsReservedDeviceName(String segment) {
        if (segment.isEmpty()) {
            return false;
        }
        int end = segment.length();
        int dot = segment.indexOf('.');
        if (dot >= 0) {
            end = dot;
        }
        int colon = segment.indexOf(':');
        if (colon >= 0 && colon < end) {
            end = colon;
        }
        String base = segment.substring(0, end).stripTrailing();
        return WINDOWS_RESERVED_DEVICE_NAME.matcher(base).matches();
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
        if (hasControlChars(containerPath)) {
            throw new IllegalArgumentException("Container path contains control characters");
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
        AtomicReference<byte[]> outBytes = new AtomicReference<>(new byte[0]);
        runDockerProcess(
                "docker exec failed",
                true,
                (stdout, cancelled, abortProcess) -> {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[(int) Math.min(8192L, (long) maxOutputBytes + 1L)];
                    long total = 0L;
                    try {
                        int n;
                        while (!cancelled.get() && (n = stdout.read(buf)) != -1) {
                            total += n;
                            if (total > maxOutputBytes) {
                                abortProcess.run();
                                throw new IllegalStateException(
                                        "docker exec failed: output exceeded maximum allowed bytes ("
                                                + maxOutputBytes + ")");
                            }
                            baos.write(buf, 0, n);
                        }
                    } finally {
                        outBytes.set(baos.toByteArray());
                    }
                },
                outBytes,
                resolveDockerBin(), "exec", resolveContainerName(), "sh", "-c", shellCmd
        );
        return new String(outBytes.get(), StandardCharsets.UTF_8);
    }

    @Override
    public void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException, InterruptedException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be non-negative: " + maxBytes);
        }
        String safePath = validateContainerPath(containerPath);
        Path safeDest = validateDestinationPath(dest);
        Path workDirReal = prepareVerifiedWorkDir();
        verifyDestinationBeforeWrite(safeDest, workDirReal);

        boolean succeeded = false;
        try {
            runDockerProcess(
                    "docker cp failed",
                    false,
                    (stdout, _cancelled, abortProcess) ->
                            TarSingleFileExtractor.extractSingleRegularFile(stdout, safeDest, maxBytes, abortProcess),
                    null,
                    resolveDockerBin(), "cp", resolveContainerName() + ":" + safePath, "-"
            );
            verifyCopiedRegularFile(safeDest, workDirReal, maxBytes);
            succeeded = true;
        } finally {
            if (!succeeded) {
                deleteDestIfParentStillVerified(safeDest, workDirReal);
            }
        }
    }

    private static void destroyProcessTree(Process process) {
        process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private void runDockerProcess(
            String failurePrefix,
            boolean mergeStderrIntoStdout,
            StdoutConsumer stdoutConsumer,
            AtomicReference<byte[]> mergedErrorSource,
            String... command
    ) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(command)
                .redirectErrorStream(mergeStderrIntoStdout)
                .start();
        InputStream stdout = p.getInputStream();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        AtomicBoolean abortedByConsumer = new AtomicBoolean(false);
        AtomicReference<Exception> consumerError = new AtomicReference<>();
        AtomicReference<byte[]> errBytes = new AtomicReference<>(new byte[0]);

        Thread stderrReader = mergeStderrIntoStdout ? null
                : Thread.ofPlatform().daemon(true).name(CP_STDERR_THREAD_NAME).start(() ->
                readBoundedStderr(p.getErrorStream(), cancelled, errBytes));

        Thread reader = Thread.ofPlatform().daemon(true).name(READER_THREAD_NAME).start(() -> {
            try (InputStream is = stdout) {
                stdoutConsumer.consume(is, cancelled, () -> {
                    abortedByConsumer.set(true);
                    destroyProcessTree(p);
                });
            } catch (IOException | RuntimeException ex) {
                if (!cancelled.get()) {
                    consumerError.compareAndSet(null, ex);
                }
            }
        });

        long joinTimeoutMs = Math.max(1L, readerJoinTimeout.toMillis());
        try {
            boolean finished = p.waitFor(commandTimeout.toMillis(), TimeUnit.MILLISECONDS);
            boolean readerTimedOut = awaitOutputThreads(p, finished, joinTimeoutMs, cancelled, reader, stderrReader);
            byte[] errRaw = mergedErrorSource != null ? mergedErrorSource.get() : errBytes.get();
            verifyProcessOutcome(
                    failurePrefix,
                    p,
                    finished,
                    readerTimedOut,
                    abortedByConsumer.get(),
                    consumerError.get(),
                    errRaw
            );
        } finally {
            cancelled.set(true);
            destroyProcessTree(p);
            interruptReaders(reader, stderrReader);
        }
    }

    private static boolean awaitOutputThreads(
            Process p,
            boolean finished,
            long joinTimeoutMs,
            AtomicBoolean cancelled,
            Thread reader,
            Thread stderrReader
    ) throws InterruptedException {
        if (!finished) {
            cancelled.set(true);
            destroyProcessTree(p);
            joinQuietly(reader, stderrReader, 500L);
            return false;
        }
        reader.join(joinTimeoutMs);
        if (stderrReader != null) {
            stderrReader.join(joinTimeoutMs);
        }
        boolean timedOut = reader.isAlive() || (stderrReader != null && stderrReader.isAlive());
        if (timedOut) {
            cancelled.set(true);
            destroyProcessTree(p);
            joinQuietly(reader, stderrReader, 500L);
        }
        return timedOut;
    }

    private void verifyProcessOutcome(
            String failurePrefix,
            Process p,
            boolean finished,
            boolean readerTimedOut,
            boolean abortedByConsumer,
            Exception recorded,
            byte[] errRaw
    ) throws IOException {
        if (abortedByConsumer && recorded != null) {
            throw asIoOrRuntime(recorded);
        }
        if (!finished) {
            throw new IllegalStateException(
                    failurePrefix + ": timed out after " + commandTimeout.toSeconds() + "s");
        }
        if (readerTimedOut) {
            long joinTimeoutMs = Math.max(1L, readerJoinTimeout.toMillis());
            throw new IllegalStateException(
                    failurePrefix + ": output stream did not close within " + joinTimeoutMs + "ms");
        }
        if (p.exitValue() != 0) {
            throw new IllegalStateException(failurePrefix + ": " + new String(errRaw, StandardCharsets.UTF_8));
        }
        if (recorded != null) {
            throw asIoOrRuntime(recorded);
        }
    }

    private static void interruptReaders(Thread reader, Thread stderrReader) {
        reader.interrupt();
        if (stderrReader != null) {
            stderrReader.interrupt();
        }
    }

    private static void readBoundedStderr(
            InputStream stderr,
            AtomicBoolean cancelled,
            AtomicReference<byte[]> errBytes
    ) {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int total = 0;
        try (InputStream es = stderr) {
            int n;
            while (!cancelled.get() && (n = es.read(buf)) != -1) {
                int keep = Math.min(n, MAX_STDERR_BYTES - total);
                if (keep > 0) {
                    baos.write(buf, 0, keep);
                    total += keep;
                }
            }
        } catch (IOException ignored) {
            // Stream closed on termination
        } finally {
            errBytes.set(baos.toByteArray());
        }
    }

    private static void joinQuietly(Thread reader, Thread stderrReader, long waitMs) throws InterruptedException {
        interruptReaders(reader, stderrReader);
        reader.join(waitMs);
        if (stderrReader != null) {
            stderrReader.join(waitMs);
        }
    }

    private static IOException asIoOrRuntime(Exception ex) {
        if (ex instanceof RuntimeException rtEx) {
            throw rtEx;
        }
        return ex instanceof IOException ioEx ? ioEx : new IOException(ex);
    }
}
