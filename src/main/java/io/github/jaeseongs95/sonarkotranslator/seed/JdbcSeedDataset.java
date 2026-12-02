package io.github.jaeseongs95.sonarkotranslator.seed;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

public class JdbcSeedDataset implements SeedDataset {

    private final String name;
    private final String fileName;
    private final int order;
    private final ObjectMapper objectMapper;
    private final Supplier<List<ObjectNode>> exporter;
    private final Predicate<JsonNode> importer;
    private final Runnable afterImport;

    public JdbcSeedDataset(
            String name,
            String fileName,
            int order,
            ObjectMapper objectMapper,
            Supplier<List<ObjectNode>> exporter,
            Predicate<JsonNode> importer
    ) {
        this(name, fileName, order, objectMapper, exporter, importer, () -> {});
    }

    public JdbcSeedDataset(
            String name,
            String fileName,
            int order,
            ObjectMapper objectMapper,
            Supplier<List<ObjectNode>> exporter,
            Predicate<JsonNode> importer,
            Runnable afterImport
    ) {
        this.name = name;
        this.fileName = fileName;
        this.order = order;
        this.objectMapper = objectMapper;
        this.exporter = exporter;
        this.importer = importer;
        this.afterImport = afterImport;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String fileName() {
        return fileName;
    }

    @Override
    public int order() {
        return order;
    }

    @Override
    public int exportTo(Path file) throws Exception {
        return JsonFileSupport.writeJsonlGz(objectMapper, file, exporter.get());
    }

    @Override
    public int importFrom(Path file) throws Exception {
        int[] imported = {0};
        JsonFileSupport.forEachJsonlGz(objectMapper, file, node -> {
            if (importer.test(node)) {
                imported[0]++;
            }
        });
        afterImport.run();
        return imported[0];
    }
}
