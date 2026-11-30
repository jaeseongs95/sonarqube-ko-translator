package io.github.jaeseongs95.sonarkotranslator.seed;

import java.nio.file.Path;

public interface SeedDataset {

    String name();

    String fileName();

    int order();

    int exportTo(Path file) throws Exception;

    int importFrom(Path file) throws Exception;
}
