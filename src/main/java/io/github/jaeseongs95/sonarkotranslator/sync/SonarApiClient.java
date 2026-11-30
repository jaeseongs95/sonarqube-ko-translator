package io.github.jaeseongs95.sonarkotranslator.sync;

import java.util.Map;

public interface SonarApiClient {

    String fetchVersion();

    Map<String, String> fetchKoMessages();
}
