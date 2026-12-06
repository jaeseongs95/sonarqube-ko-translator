package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.service.BoundedByteStreams;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Shared non-following container JAR opener and bounded entry decompression reader.
 * Enforces per-entry, per-JAR, and per-sync-run decompressed byte ceilings based on actual bytes read.
 */
final class BoundedJarReader {

    static final long DEFAULT_MAX_JAR_FILE_BYTES = ContainerBridge.DEFAULT_MAX_FILE_BYTES;
    static final long DEFAULT_MAX_ENTRY_BYTES = 16L * 1024 * 1024;
    static final long DEFAULT_MAX_APP_JAR_DECOMPRESSED_BYTES = 64L * 1024 * 1024;
    static final long DEFAULT_MAX_PLUGIN_JAR_DECOMPRESSED_BYTES = 256L * 1024 * 1024;
    static final long DEFAULT_MAX_SYNC_DECOMPRESSED_BYTES = 1024L * 1024 * 1024;

    private BoundedJarReader() {
    }

    static DecompressionBudget appJarBudget() {
        return new DecompressionBudget(
                DEFAULT_MAX_JAR_FILE_BYTES,
                DEFAULT_MAX_ENTRY_BYTES,
                DEFAULT_MAX_APP_JAR_DECOMPRESSED_BYTES,
                DEFAULT_MAX_APP_JAR_DECOMPRESSED_BYTES
        );
    }

    static DecompressionBudget pluginScanBudget() {
        return new DecompressionBudget(
                DEFAULT_MAX_JAR_FILE_BYTES,
                DEFAULT_MAX_ENTRY_BYTES,
                DEFAULT_MAX_PLUGIN_JAR_DECOMPRESSED_BYTES,
                DEFAULT_MAX_SYNC_DECOMPRESSED_BYTES
        );
    }

    static final class DecompressionBudget {

        private final long maxJarFileBytes;
        private final long maxEntryBytes;
        private final long maxPerJarDecompressedBytes;
        private final long maxTotalDecompressedBytes;
        private long totalDecompressedBytes;

        DecompressionBudget(
                long maxJarFileBytes,
                long maxEntryBytes,
                long maxPerJarDecompressedBytes,
                long maxTotalDecompressedBytes
        ) {
            if (maxJarFileBytes <= 0 || maxEntryBytes <= 0
                    || maxPerJarDecompressedBytes <= 0 || maxTotalDecompressedBytes <= 0) {
                throw new IllegalArgumentException("All JAR byte ceilings must be positive");
            }
            this.maxJarFileBytes = maxJarFileBytes;
            this.maxEntryBytes = maxEntryBytes;
            this.maxPerJarDecompressedBytes = maxPerJarDecompressedBytes;
            this.maxTotalDecompressedBytes = maxTotalDecompressedBytes;
        }

        long maxJarFileBytes() {
            return maxJarFileBytes;
        }

        JarSession openVerifiedJar(Path jarPath) throws IOException {
            BasicFileAttributes attrs = BoundedByteStreams.verifyRegularFileNoFollow(jarPath);
            if (attrs.size() > maxJarFileBytes) {
                throw new IOException("Container JAR file exceeds maximum allowed bytes: " + maxJarFileBytes);
            }
            return new JarSession(new JarFile(jarPath.toFile()), this);
        }
    }

    static final class JarSession implements AutoCloseable {

        private final JarFile jarFile;
        private final DecompressionBudget budget;
        private long jarDecompressedBytes;

        private JarSession(JarFile jarFile, DecompressionBudget budget) {
            this.jarFile = jarFile;
            this.budget = budget;
        }

        JarFile jarFile() {
            return jarFile;
        }

        byte[] readEntryBytes(JarEntry entry) throws IOException {
            long remainingInJar = budget.maxPerJarDecompressedBytes - jarDecompressedBytes;
            long remainingInSync = budget.maxTotalDecompressedBytes - budget.totalDecompressedBytes;
            long effectiveMax = Math.max(0L, Math.min(budget.maxEntryBytes, Math.min(remainingInJar, remainingInSync)));
            String label = effectiveMax == budget.maxEntryBytes
                    ? "JAR entry '" + entry.getName() + "'"
                    : (remainingInJar <= remainingInSync ? "JAR decompressed content" : "Total decompressed JAR content");
            long reportedCeiling = effectiveMax == budget.maxEntryBytes
                    ? budget.maxEntryBytes
                    : (remainingInJar <= remainingInSync
                    ? budget.maxPerJarDecompressedBytes
                    : budget.maxTotalDecompressedBytes);

            try (InputStream raw = jarFile.getInputStream(entry)) {
                byte[] bytes;
                try {
                    bytes = BoundedByteStreams.readAllBounded(raw, effectiveMax, label);
                } catch (IOException ex) {
                    if (ex.getMessage() != null && ex.getMessage().contains("exceeds maximum allowed bytes")) {
                        throw new IOException(label + " exceeds maximum allowed bytes: " + reportedCeiling, ex);
                    }
                    throw ex;
                }
                jarDecompressedBytes += bytes.length;
                budget.totalDecompressedBytes += bytes.length;
                return bytes;
            }
        }

        @Override
        public void close() throws IOException {
            jarFile.close();
        }
    }
}
