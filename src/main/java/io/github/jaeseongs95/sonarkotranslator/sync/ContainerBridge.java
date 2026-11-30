package io.github.jaeseongs95.sonarkotranslator.sync;

import java.io.IOException;
import java.nio.file.Path;

public interface ContainerBridge {

    String exec(String shellCmd) throws IOException, InterruptedException;

    void copyFromContainer(String containerPath, Path dest) throws IOException, InterruptedException;

    Path createWorkTempFile(String prefix, String suffix) throws IOException;
}
