package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.sync.BoundedJarReader.DecompressionBudget;
import io.github.jaeseongs95.sonarkotranslator.sync.BoundedJarReader.JarSession;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.jar.JarEntry;

final class JarClassScanner {

    private JarClassScanner() {
    }

    static void scanClassEntries(
            Path jarPath,
            Predicate<String> entryNameFilter,
            BiConsumer<String, byte[]> consumer,
            DecompressionBudget budget
    ) throws IOException {
        try (JarSession session = budget.openVerifiedJar(jarPath)) {
            Enumeration<JarEntry> entries = session.jarFile().entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!entryNameFilter.test(name)) {
                    continue;
                }
                consumer.accept(name, session.readEntryBytes(entry));
            }
        }
    }
}
