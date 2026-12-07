package io.github.jaeseongs95.sonarkotranslator.service;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * Enforces streaming byte ceilings and non-following regular-file checks across file and network inputs.
 */
public final class BoundedByteStreams {

    private BoundedByteStreams() {
    }

    public static InputStream limit(InputStream in, long maxBytes, String label) {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be non-negative: " + maxBytes);
        }
        return new BoundedInputStream(in, maxBytes, label);
    }

    public static byte[] readAllBounded(InputStream in, long maxBytes, String label) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be non-negative: " + maxBytes);
        }
        if (maxBytes > Integer.MAX_VALUE - 8L) {
            throw new IllegalArgumentException("maxBytes exceeds maximum array size: " + maxBytes);
        }
        InputStream bounded = limit(in, maxBytes, label);
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(8192L, Math.max(32L, maxBytes)));
        byte[] buffer = new byte[(int) Math.min(8192L, maxBytes + 1L)];
        int n;
        while ((n = bounded.read(buffer)) != -1) {
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    public static BasicFileAttributes verifyRegularFileNoFollow(Path path) throws IOException {
        BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile() || attrs.isSymbolicLink() || attrs.isOther()) {
            throw new IOException("Non-regular file rejected: " + path);
        }
        return attrs;
    }

    public static byte[] readRegularFileBytesNoFollow(Path path, long maxBytes, String label) throws IOException {
        if (maxBytes < 0) {
            throw new IllegalArgumentException("maxBytes must be non-negative: " + maxBytes);
        }
        BasicFileAttributes attrs = verifyRegularFileNoFollow(path);
        if (attrs.size() > maxBytes) {
            throw new IOException(label + " exceeds maximum allowed bytes: " + maxBytes);
        }
        try (InputStream in = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            return readAllBounded(in, maxBytes, label);
        }
    }

    private static final class BoundedInputStream extends FilterInputStream {

        private static final int SKIP_BUFFER_SIZE = 8192;
        private final long maxBytes;
        private final String label;
        private long totalRead;

        BoundedInputStream(InputStream in, long maxBytes, String label) {
            super(in);
            this.maxBytes = maxBytes;
            this.label = label;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) {
                advance(1);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            long allowedAttempt = saturatingRemainingPlusOne();
            int cappedLen = (int) Math.min(len, allowedAttempt);
            int n = super.read(b, off, cappedLen);
            if (n > 0) {
                advance(n);
            }
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            if (n <= 0) {
                return 0L;
            }
            byte[] discard = new byte[(int) Math.min(SKIP_BUFFER_SIZE, n)];
            long skipped = 0L;
            while (skipped < n) {
                int toRead = (int) Math.min(discard.length, n - skipped);
                int r = read(discard, 0, toRead);
                if (r == -1) {
                    break;
                }
                skipped += r;
            }
            return skipped;
        }

        @Override
        public boolean markSupported() {
            return false;
        }

        @Override
        public void mark(int readlimit) {
            // Mark/reset disabled to preserve monotonic byte-ceiling accounting
        }

        @Override
        public void reset() throws IOException {
            throw new IOException("mark/reset not supported");
        }

        private long saturatingRemainingPlusOne() {
            long rem = maxBytes - totalRead;
            if (rem < 0) {
                return 1L;
            }
            return rem >= Integer.MAX_VALUE ? Integer.MAX_VALUE : rem + 1L;
        }

        private void advance(long count) throws IOException {
            totalRead += count;
            if (totalRead > maxBytes) {
                throw new IOException(label + " exceeds maximum allowed bytes: " + maxBytes);
            }
        }
    }
}
