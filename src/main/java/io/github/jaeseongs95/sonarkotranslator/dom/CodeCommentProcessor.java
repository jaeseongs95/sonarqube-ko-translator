package io.github.jaeseongs95.sonarkotranslator.dom;

import java.util.List;
import java.util.Map;

public interface CodeCommentProcessor {

    String mapSyntaxStyle(String language);

    List<LineCommentSpan> extractCommentSpans(String code, String language);

    String replaceComments(String code, String language, Map<String, String> koById);
}
