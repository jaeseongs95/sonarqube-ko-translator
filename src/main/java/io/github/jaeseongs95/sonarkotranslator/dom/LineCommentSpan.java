package io.github.jaeseongs95.sonarkotranslator.dom;

public record LineCommentSpan(int lineIndex, int startOffset, int endOffset, String prefix, String body, String suffix) {
}
