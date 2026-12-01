package io.github.jaeseongs95.sonarkotranslator.seed;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

public final class JsonFileSupport {

    static final long DEFAULT_MAX_JSON_BYTES = 64L * 1024 * 1024;
    static final long DEFAULT_MAX_JSONL_BYTES = 256L * 1024 * 1024;
    static final int DEFAULT_MAX_LINE_CHARS = 2 * 1024 * 1024;

    private JsonFileSupport() {
    }

    public static JsonNode readJsonAny(ObjectMapper mapper, Path path) throws Exception {
        return readJsonAny(mapper, path, DEFAULT_MAX_JSON_BYTES);
    }

    static JsonNode readJsonAny(ObjectMapper mapper, Path path, long maxBytes) throws Exception {
        if (path.getFileName().toString().endsWith(".gz")) {
            try (InputStream gis = new BoundedInputStream(new GZIPInputStream(Files.newInputStream(path)), maxBytes)) {
                return mapper.readTree(gis.readAllBytes());
            }
        }
        if (Files.size(path) > maxBytes) {
            throw new IOException("JSON file exceeds maximum allowed bytes: " + maxBytes);
        }
        return mapper.readTree(Files.readAllBytes(path));
    }

    public static ObjectNode rowToObjectNode(ObjectMapper mapper, ResultSet rs, List<String> columns) throws SQLException {
        ObjectNode node = mapper.createObjectNode();
        for (String col : columns) {
            node.put(col, rs.getString(col));
        }
        return node;
    }

    public static Object[] extractStringFields(JsonNode node, List<String> columns) {
        Object[] values = new Object[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            values[i] = node.get(columns.get(i)).asString();
        }
        return values;
    }

    public static int writeJsonlGz(ObjectMapper mapper, Path outFile, List<ObjectNode> rows) throws Exception {
        int count = 0;
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(
                new GZIPOutputStream(Files.newOutputStream(outFile)), StandardCharsets.UTF_8))) {
            for (ObjectNode row : rows) {
                bw.write(mapper.writeValueAsString(row));
                bw.newLine();
                count++;
            }
        }
        return count;
    }

    public static int forEachJsonlGz(ObjectMapper mapper, Path inFile, Consumer<JsonNode> consumer) throws Exception {
        return forEachJsonlGz(mapper, inFile, consumer, DEFAULT_MAX_JSONL_BYTES, DEFAULT_MAX_LINE_CHARS);
    }

    static int forEachJsonlGz(
            ObjectMapper mapper,
            Path inFile,
            Consumer<JsonNode> consumer,
            long maxTotalBytes,
            int maxLineChars
    ) throws Exception {
        if (!Files.exists(inFile)) {
            return 0;
        }
        int count = 0;
        try (Reader reader = new BufferedReader(new InputStreamReader(
                new BoundedInputStream(new GZIPInputStream(Files.newInputStream(inFile)), maxTotalBytes),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = readBoundedLine(reader, maxLineChars)) != null) {
                if (line.isBlank()) {
                    continue;
                }
                consumer.accept(mapper.readTree(line));
                count++;
            }
        }
        return count;
    }

    private static String readBoundedLine(Reader reader, int maxLineChars) throws IOException {
        StringBuilder sb = new StringBuilder(Math.min(256, maxLineChars));
        int ch;
        boolean sawChar = false;
        while ((ch = reader.read()) != -1) {
            sawChar = true;
            if (ch == '\n') {
                break;
            }
            if (ch == '\r') {
                continue;
            }
            if (sb.length() >= maxLineChars) {
                throw new IOException("JSONL line exceeds maximum allowed characters: " + maxLineChars);
            }
            sb.append((char) ch);
        }
        return sawChar ? sb.toString() : null;
    }

    static final class BoundedInputStream extends FilterInputStream {

        private final long maxBytes;
        private long totalRead;

        BoundedInputStream(InputStream in, long maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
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
            int n = super.read(b, off, len);
            if (n > 0) {
                advance(n);
            }
            return n;
        }

        private void advance(long count) throws IOException {
            totalRead += count;
            if (totalRead > maxBytes) {
                throw new IOException("Decompressed stream exceeds maximum allowed bytes: " + maxBytes);
            }
        }
    }
}
