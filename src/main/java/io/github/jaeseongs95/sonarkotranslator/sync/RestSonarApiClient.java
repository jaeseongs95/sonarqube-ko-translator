package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class RestSonarApiClient implements SonarApiClient {

    private final RestClient restClient;
    private final ObjectMapper objectMapper;

    public RestSonarApiClient(
            L10nAppProperties props,
            ObjectMapper objectMapper,
            ObjectProvider<RestClient.Builder> builderProvider
    ) {
        this.objectMapper = objectMapper;
        RestClient.Builder builder = builderProvider.getIfAvailable(RestClient::builder);
        this.restClient = builder.baseUrl(props.getApiUrl()).build();
    }

    @Override
    public String fetchVersion() {
        String raw = restClient.get().uri("/api/system/status").retrieve().body(String.class);
        return objectMapper.readTree(raw).path("version").asString("unknown");
    }

    @Override
    public Map<String, String> fetchKoMessages() {
        String raw = restClient.get().uri("/api/l10n/index?locale=ko").retrieve().body(String.class);
        JsonNode msgs = objectMapper.readTree(raw).path("messages");
        Map<String, String> out = new HashMap<>();
        for (var entry : msgs.properties()) {
            out.put(entry.getKey(), entry.getValue().asString(""));
        }
        return out;
    }
}
