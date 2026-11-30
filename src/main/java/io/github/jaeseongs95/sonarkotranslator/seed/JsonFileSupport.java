package io.github.jaeseongs95.sonarkotranslator.seed;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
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

    private JsonFileSupport() {
    }

    public static JsonNode readJsonAny(ObjectMapper mapper, Path path) throws Exception {
        if (path.getFileName().toString().endsWith(".gz")) {
            try (GZIPInputStream gis = new GZIPInputStream(Files.newInputStream(path))) {
                return mapper.readTree(gis.readAllBytes());
            }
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
        if (!Files.exists(inFile)) {
            return 0;
        }
        int count = 0;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(inFile)), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                consumer.accept(mapper.readTree(line));
                count++;
            }
        }
        return count;
    }
}
