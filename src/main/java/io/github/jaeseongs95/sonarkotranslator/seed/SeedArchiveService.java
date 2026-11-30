package io.github.jaeseongs95.sonarkotranslator.seed;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Coordinates portable gzip JSONL seed export and ANSI SQL import across registered {@link SeedDataset}s.
 */
@Service
public class SeedArchiveService {

    private final List<SeedDataset> datasets;

    public SeedArchiveService(List<SeedDataset> datasets) {
        this.datasets = datasets.stream()
                .sorted(Comparator.comparingInt(SeedDataset::order))
                .toList();
    }

    public Map<String, Integer> exportSeed(Path outDir) throws Exception {
        Files.createDirectories(outDir);
        Map<String, Integer> counts = new LinkedHashMap<>();
        StringBuilder summary = new StringBuilder("EXPORTED");
        for (SeedDataset dataset : datasets) {
            Path file = outDir.resolve(dataset.fileName());
            int count = dataset.exportTo(file);
            counts.put(dataset.name(), count);
            summary.append(' ').append(dataset.name()).append('=').append(count)
                    .append(" (").append(Files.size(file)).append("B)");
        }
        System.out.println(summary);
        return counts;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Integer> importSeed(Path seedDir) throws Exception {
        Map<String, Integer> counts = new LinkedHashMap<>();
        StringBuilder summary = new StringBuilder("IMPORTED_SEED");
        for (SeedDataset dataset : datasets) {
            Path file = seedDir.resolve(dataset.fileName());
            int count = Files.exists(file) ? dataset.importFrom(file) : 0;
            counts.put(dataset.name(), count);
            summary.append(' ').append(dataset.name()).append('=').append(count);
        }
        System.out.println(summary);
        return counts;
    }
}
