package io.github.jaeseongs95.sonarkotranslator.sync;

import java.io.IOException;
import java.nio.file.Path;

public interface ContainerBridge {

    long DEFAULT_MAX_FILE_BYTES = 256L * 1024 * 1024;

    String exec(String shellCmd) throws IOException, InterruptedException;

    void copyFromContainer(String containerPath, Path dest, long maxBytes) throws IOException, InterruptedException;

    default void copyFromContainer(String containerPath, Path dest) throws IOException, InterruptedException {
        copyFromContainer(containerPath, dest, DEFAULT_MAX_FILE_BYTES);
    }

    Path createWorkTempFile(String prefix, String suffix) throws IOException;

    void deleteWorkTempFile(Path tempFile);
}
