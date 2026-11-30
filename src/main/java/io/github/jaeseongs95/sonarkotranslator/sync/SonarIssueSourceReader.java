package io.github.jaeseongs95.sonarkotranslator.sync;

import java.util.Map;

public interface SonarIssueSourceReader {

    Map<String, IssueSourceRow> readDistinctIssueMessages() throws Exception;
}
