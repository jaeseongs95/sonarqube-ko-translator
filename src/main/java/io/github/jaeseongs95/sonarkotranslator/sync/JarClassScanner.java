package io.github.jaeseongs95.sonarkotranslator.sync;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

final class JarClassScanner {

    private JarClassScanner() {
    }

    static void scanClassEntries(
            Path jarPath,
            Predicate<String> entryNameFilter,
            BiConsumer<String, byte[]> consumer
    ) throws IOException {
        try (JarFile jf = new JarFile(jarPath.toFile())) {
            Enumeration<JarEntry> entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!entryNameFilter.test(name)) {
                    continue;
                }
                try (InputStream is = jf.getInputStream(entry)) {
                    consumer.accept(name, is.readAllBytes());
                }
            }
        }
    }
}
