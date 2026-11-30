package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.stereotype.Component;

@Component
public class DockerContainerBridge implements ContainerBridge {

    private final L10nAppProperties props;

    public DockerContainerBridge(L10nAppProperties props) {
        this.props = props;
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

    @Override
    public String exec(String shellCmd) throws IOException, InterruptedException {
        return runDocker("docker exec failed", resolveDockerBin(), "exec", props.getSonarContainer(), "sh", "-c", shellCmd);
    }

    @Override
    public void copyFromContainer(String containerPath, Path dest) throws IOException, InterruptedException {
        runDocker("docker cp failed", resolveDockerBin(), "cp", props.getSonarContainer() + ":" + containerPath, dest.toString());
    }

    private static String runDocker(String failurePrefix, String... command) throws IOException, InterruptedException {
        Process p = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException(failurePrefix + ": " + out);
        }
        return out;
    }
}
