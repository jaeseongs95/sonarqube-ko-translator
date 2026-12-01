package io.github.jaeseongs95.sonarkotranslator.seed;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class JsonFileSupportTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void enforcesDecompressedByteLimitsAndLineLimits(@TempDir Path tempDir) throws Exception {
        Path plainLarge = tempDir.resolve("large.json");
        Files.writeString(plainLarge, "{\"k\":\"" + "a".repeat(200) + "\"}", StandardCharsets.UTF_8);
        JsonNode okPlain = JsonFileSupport.readJsonAny(mapper, plainLarge);
        assertThat(okPlain.get("k").asString()).hasSize(200);
        assertThatThrownBy(() -> JsonFileSupport.readJsonAny(mapper, plainLarge, 32))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("maximum allowed bytes");

        Path gzBomb = tempDir.resolve("bomb.json.gz");
        try (OutputStream os = new GZIPOutputStream(Files.newOutputStream(gzBomb))) {
            os.write(("{\"k\":\"" + "z".repeat(4096) + "\"}").getBytes(StandardCharsets.UTF_8));
        }
        assertThatThrownBy(() -> JsonFileSupport.readJsonAny(mapper, gzBomb, 256))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("maximum allowed bytes");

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
                .hasMessageContaining("maximum allowed bytes");

        assertThat(JsonFileSupport.forEachJsonlGz(mapper, tempDir.resolve("missing.jsonl.gz"), n -> {}))
                .isZero();

        // Single-byte read() boundary and overflow on BoundedInputStream
        try (var bis = new JsonFileSupport.BoundedInputStream(
                new java.io.ByteArrayInputStream(new byte[]{10, 20}), 2L)) {
            assertThat(bis.read()).isEqualTo(10);
            assertThat(bis.read()).isEqualTo(20);
            assertThat(bis.read()).isEqualTo(-1);
        }
        try (var overflowBis = new JsonFileSupport.BoundedInputStream(
                new java.io.ByteArrayInputStream(new byte[]{10, 20}), 1L)) {
            assertThat(overflowBis.read()).isEqualTo(10);
            assertThatThrownBy(overflowBis::read)
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("maximum allowed bytes");
        }
    }
}
