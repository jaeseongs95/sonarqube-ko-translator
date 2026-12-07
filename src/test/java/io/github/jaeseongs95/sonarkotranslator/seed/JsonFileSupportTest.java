package io.github.jaeseongs95.sonarkotranslator.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.jaeseongs95.sonarkotranslator.service.BoundedByteStreams;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class JsonFileSupportTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void enforcesStreamingPlainAndDecompressedByteLimitsAndLineLimits(@TempDir Path tempDir) throws Exception {
        Path plainLarge = tempDir.resolve("large.json");
        Files.writeString(plainLarge, "{\"k\":\"" + "a".repeat(200) + "\"}", StandardCharsets.UTF_8);
        JsonNode okPlain = JsonFileSupport.readJsonAny(mapper, plainLarge);
        assertThat(okPlain.get("k").asString()).hasSize(200);
        assertThatThrownBy(() -> JsonFileSupport.readJsonAny(mapper, plainLarge, 32))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThatThrownBy(() -> JsonFileSupport.readJsonAny(mapper, plainLarge, -1))
                .isInstanceOf(IllegalArgumentException.class);

        // Input whose metadata reports 0 bytes at Files.size() check time, then streams > maxBytes while reading
        byte[] growingPayload = ("{\"k\":\"v\"}" + " ".repeat(512)).getBytes(StandardCharsets.UTF_8);
        Path zeroStatGrowingPath = zeroSizeStreamingPath("growing.json", growingPayload);
        AtomicInteger parserReceivedBytes = new AtomicInteger();
        ObjectMapper recordingMapper = new ObjectMapper() {
            @Override
            public JsonNode readTree(byte[] content) throws JacksonException {
                parserReceivedBytes.set(content.length);
                return super.readTree(content);
            }
        };
        assertThat(Files.size(zeroStatGrowingPath)).isZero();
        assertThatThrownBy(() -> JsonFileSupport.readJsonAny(recordingMapper, zeroStatGrowingPath, 128))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");
        assertThat(parserReceivedBytes.get())
                .as("Oversized plain stream must abort before passing bytes to ObjectMapper")
                .isZero();

        JsonNode withinStreamingCap = JsonFileSupport.readJsonAny(recordingMapper, zeroStatGrowingPath, 1024);
        assertThat(withinStreamingCap.get("k").asString()).isEqualTo("v");
        assertThat(parserReceivedBytes.get()).isEqualTo(growingPayload.length);

        Path gzBomb = tempDir.resolve("bomb.json.gz");
        try (OutputStream os = new GZIPOutputStream(Files.newOutputStream(gzBomb))) {
            os.write(("{\"k\":\"" + "z".repeat(4096) + "\"}").getBytes(StandardCharsets.UTF_8));
        }
        assertThatThrownBy(() -> JsonFileSupport.readJsonAny(mapper, gzBomb, 256))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");

        Path jsonl = tempDir.resolve("rows.jsonl.gz");
        try (OutputStream os = new GZIPOutputStream(Files.newOutputStream(jsonl))) {
            os.write("{\"a\":1}\r\n\n{\"a\":2}\n".getBytes(StandardCharsets.UTF_8));
        }
        List<Integer> vals = new ArrayList<>();
        int read = JsonFileSupport.forEachJsonlGz(mapper, jsonl, n -> vals.add(n.get("a").asInt()), 1024, 128);
        assertThat(read).isEqualTo(2);
        assertThat(vals).containsExactly(1, 2);

        assertThatThrownBy(() -> JsonFileSupport.forEachJsonlGz(mapper, jsonl, n -> {}, 1024, 3))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("maximum allowed characters");

        assertThatThrownBy(() -> JsonFileSupport.forEachJsonlGz(mapper, jsonl, n -> {}, 5, 128))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("exceeds maximum allowed bytes");

        assertThat(JsonFileSupport.forEachJsonlGz(mapper, tempDir.resolve("missing.jsonl.gz"), n -> {}))
                .isZero();

        // Single-byte and zero-length read boundaries on BoundedByteStreams
        assertThatThrownBy(() -> BoundedByteStreams.limit(new ByteArrayInputStream(new byte[0]), -1L, "bad"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BoundedByteStreams.readAllBounded(new ByteArrayInputStream(new byte[0]), -1L, "bad"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> BoundedByteStreams.readAllBounded(new ByteArrayInputStream(new byte[0]), Long.MAX_VALUE, "bad"))
                .isInstanceOf(IllegalArgumentException.class);
        try (InputStream bis = BoundedByteStreams.limit(new ByteArrayInputStream(new byte[]{10, 20}), 2L, "test")) {
            assertThat(bis.read(new byte[4], 0, 0)).isZero();
            assertThat(bis.read()).isEqualTo(10);
            assertThat(bis.read()).isEqualTo(20);
            assertThat(bis.read()).isEqualTo(-1);
        }
        try (InputStream overflowBis = BoundedByteStreams.limit(new ByteArrayInputStream(new byte[]{10, 20, 30}), 1L, "test")) {
            assertThat(overflowBis.read()).isEqualTo(10);
            assertThatThrownBy(overflowBis::read)
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("exceeds maximum allowed bytes");
            assertThatThrownBy(() -> overflowBis.read(new byte[4], 0, 4))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("exceeds maximum allowed bytes");
        }

        // BoundedInputStream.skip(long) and mark/reset boundaries
        try (InputStream skipOverflow = BoundedByteStreams.limit(new ByteArrayInputStream(new byte[100]), 4L, "test")) {
            assertThat(skipOverflow.skip(0)).isZero();
            assertThat(skipOverflow.skip(-5)).isZero();
            assertThat(skipOverflow.markSupported()).isFalse();
            skipOverflow.mark(16);
            assertThatThrownBy(skipOverflow::reset).isInstanceOf(IOException.class);
            assertThatThrownBy(() -> skipOverflow.skip(50))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("exceeds maximum allowed bytes");
        }
        try (InputStream skipNBytesOverflow = BoundedByteStreams.limit(new ByteArrayInputStream(new byte[100]), 4L, "test")) {
            assertThatThrownBy(() -> skipNBytesOverflow.skipNBytes(5))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("exceeds maximum allowed bytes");
        }
        try (InputStream skipMixed = BoundedByteStreams.limit(new ByteArrayInputStream(new byte[]{1, 2, 3, 4, 5}), 4L, "test")) {
            assertThat(skipMixed.skip(2)).isEqualTo(2L);
            assertThat(skipMixed.read()).isEqualTo(3);
            assertThat(skipMixed.skip(1)).isEqualTo(1L);
            assertThatThrownBy(() -> skipMixed.skip(1))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("exceeds maximum allowed bytes");
        }
        try (InputStream skipToEofWithinCap = BoundedByteStreams.limit(new ByteArrayInputStream(new byte[]{1, 2, 3}), 4L, "test")) {
            assertThat(skipToEofWithinCap.skip(50)).isEqualTo(3L);
            assertThat(skipToEofWithinCap.read()).isEqualTo(-1);
        }
        try (InputStream largeSkip = BoundedByteStreams.limit(new ByteArrayInputStream(new byte[20_000]), 20_000L, "test")) {
            assertThat(largeSkip.skip(10_000)).isEqualTo(10_000L);
            assertThat(largeSkip.readAllBytes()).hasSize(10_000);
        }
    }

    private static Path zeroSizeStreamingPath(String fileName, byte[] streamBytes) {
        FileSystemProvider provider = new FileSystemProvider() {
            @Override
            public String getScheme() {
                return "memstream";
            }

            @Override
            public InputStream newInputStream(Path path, OpenOption... options) {
                return new ByteArrayInputStream(streamBytes);
            }

            @Override
            public <A extends BasicFileAttributes> A readAttributes(Path path, Class<A> type, LinkOption... options) {
                BasicFileAttributes attrs = new BasicFileAttributes() {
                    @Override
                    public FileTime lastModifiedTime() {
                        return FileTime.fromMillis(0);
                    }

                    @Override
                    public FileTime lastAccessTime() {
                        return FileTime.fromMillis(0);
                    }

                    @Override
                    public FileTime creationTime() {
                        return FileTime.fromMillis(0);
                    }

                    @Override
                    public boolean isRegularFile() {
                        return true;
                    }

                    @Override
                    public boolean isDirectory() {
                        return false;
                    }

                    @Override
                    public boolean isSymbolicLink() {
                        return false;
                    }

                    @Override
                    public boolean isOther() {
                        return false;
                    }

                    @Override
                    public long size() {
                        return 0L;
                    }

                    @Override
                    public Object fileKey() {
                        return null;
                    }
                };
                return type.cast(attrs);
            }

            @Override
            public FileSystem newFileSystem(URI uri, Map<String, ?> env) {
                throw new UnsupportedOperationException();
            }

            @Override
            public FileSystem getFileSystem(URI uri) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Path getPath(URI uri) {
                throw new UnsupportedOperationException();
            }

            @Override
            public SeekableByteChannel newByteChannel(Path path, Set<? extends OpenOption> options, FileAttribute<?>... attrs) {
                throw new UnsupportedOperationException();
            }

            @Override
            public DirectoryStream<Path> newDirectoryStream(Path dir, DirectoryStream.Filter<? super Path> filter) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void createDirectory(Path dir, FileAttribute<?>... attrs) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void delete(Path path) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void copy(Path source, Path target, CopyOption... options) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void move(Path source, Path target, CopyOption... options) {
                throw new UnsupportedOperationException();
            }

            @Override
            public boolean isSameFile(Path path, Path path2) {
                return path.equals(path2);
            }

            @Override
            public boolean isHidden(Path path) {
                return false;
            }

            @Override
            public FileStore getFileStore(Path path) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void checkAccess(Path path, AccessMode... modes) {
            }

            @Override
            public <V extends FileAttributeView> V getFileAttributeView(Path path, Class<V> type, LinkOption... options) {
                return null;
            }

            @Override
            public Map<String, Object> readAttributes(Path path, String attributes, LinkOption... options) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void setAttribute(Path path, String attribute, Object value, LinkOption... options) {
                throw new UnsupportedOperationException();
            }
        };

        FileSystem fs = new FileSystem() {
            @Override
            public FileSystemProvider provider() {
                return provider;
            }

            @Override
            public void close() {
            }

            @Override
            public boolean isOpen() {
                return true;
            }

            @Override
            public boolean isReadOnly() {
                return true;
            }

            @Override
            public String getSeparator() {
                return "/";
            }

            @Override
            public Iterable<Path> getRootDirectories() {
                return List.of();
            }

            @Override
            public Iterable<FileStore> getFileStores() {
                return List.of();
            }

            @Override
            public Set<String> supportedFileAttributeViews() {
                return Set.of("basic");
            }

            @Override
            public Path getPath(String first, String... more) {
                return zeroSizeStreamingPath(first, streamBytes);
            }

            @Override
            public PathMatcher getPathMatcher(String syntaxAndPattern) {
                throw new UnsupportedOperationException();
            }

            @Override
            public UserPrincipalLookupService getUserPrincipalLookupService() {
                throw new UnsupportedOperationException();
            }

            @Override
            public WatchService newWatchService() {
                throw new UnsupportedOperationException();
            }
        };

        return new Path() {
            @Override
            public FileSystem getFileSystem() {
                return fs;
            }

            @Override
            public boolean isAbsolute() {
                return true;
            }

            @Override
            public Path getRoot() {
                return null;
            }

            @Override
            public Path getFileName() {
                return this;
            }

            @Override
            public Path getParent() {
                return null;
            }

            @Override
            public int getNameCount() {
                return 1;
            }

            @Override
            public Path getName(int index) {
                return this;
            }

            @Override
            public Path subpath(int beginIndex, int endIndex) {
                return this;
            }

            @Override
            public boolean startsWith(Path other) {
                return false;
            }

            @Override
            public boolean endsWith(Path other) {
                return false;
            }

            @Override
            public Path normalize() {
                return this;
            }

            @Override
            public Path resolve(Path other) {
                return other;
            }

            @Override
            public Path relativize(Path other) {
                return other;
            }

            @Override
            public URI toUri() {
                return URI.create("memstream:///" + fileName);
            }

            @Override
            public Path toAbsolutePath() {
                return this;
            }

            @Override
            public Path toRealPath(LinkOption... options) {
                return this;
            }

            @Override
            public WatchKey register(WatchService watcher, WatchEvent.Kind<?>[] events, WatchEvent.Modifier... modifiers) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Iterator<Path> iterator() {
                return List.<Path>of(this).iterator();
            }

            @Override
            public int compareTo(Path other) {
                return fileName.compareTo(other.toString());
            }

            @Override
            public String toString() {
                return fileName;
            }
        };
    }
}
