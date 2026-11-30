package io.github.jaeseongs95.sonarkotranslator.transform;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jaeseongs95.sonarkotranslator.cache.CacheSnapshot;
import io.github.jaeseongs95.sonarkotranslator.cache.CompiledIssueTemplate;
import io.github.jaeseongs95.sonarkotranslator.cache.IssueMsgKey;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

class IssueMessageTranslatorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final IssueMessageTranslator translator = new IssueMessageTranslator();

    @Test
    void translatesExactAndTemplatedMessagesWithFormattingRemap() throws Exception {
        CacheSnapshot snap = new CacheSnapshot(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(
                        new IssueMsgKey("java:S9428", "Make this MessageDigest a local variable."),
                        "이 MessageDigest를 지역 변수로 만드세요.",
                        new IssueMsgKey("*", "Generic static message."),
                        "일반 정적 메시지입니다."
                ),
                Map.of(
                        "java:S1845", List.of(
                                new CompiledIssueTemplate(
                                        "java:S1845",
                                        Pattern.compile("^Rename field \"([^\"]++)\" to prevent clash with \"([^\"]++)\"\\.$"),
                                        "\"$2\"와(과)의 충돌을 방지하려면 \"$1\" 필드의 이름을 변경하세요.",
                                        50
                                )
                        ),
                        "*", List.of(
                                new CompiledIssueTemplate(
                                        "*",
                                        Pattern.compile("^Prefer `([^`]++)` over `([^`]++)`\\.$"),
                                        "`$2` 대신 `$1` 사용을 권장합니다.",
                                        60
                                )
                        )
                ),
                OffsetDateTime.now()
        );

        assertThat(translator.translate("java:S9428", null, null, snap)).isNull();
        assertThat(translator.translate("java:S9428", "Make this MessageDigest a local variable.", null, CacheSnapshot.EMPTY)).isNull();

        ArrayNode exactFmt = (ArrayNode) mapper.readTree("[{\"start\":10,\"end\":23,\"type\":\"CODE\"},{\"start\":999,\"end\":1005,\"type\":\"CODE\"},{\"start\":1,\"end\":2,\"type\":\"\"}]");
        var exactRes = translator.translate("java:S9428", "Make this MessageDigest a local variable.", exactFmt, snap);
        assertThat(exactRes).isNotNull();
        assertThat(exactRes.text()).isEqualTo("이 MessageDigest를 지역 변수로 만드세요.");
        assertThat(exactRes.remappedFormattings()).hasSize(1);
        assertThat(exactRes.remappedFormattings().get(0).start()).isEqualTo(exactRes.text().indexOf("MessageDigest"));

        var wildExact = translator.translate("other:S1", "Generic static message.", null, snap);
        assertThat(wildExact).isNotNull();
        assertThat(wildExact.text()).isEqualTo("일반 정적 메시지입니다.");

        String srcDyn = "Rename field \"FOO\" to prevent clash with \"foo\".";
        ArrayNode dynFmt = (ArrayNode) mapper.readTree("[{\"start\":14,\"end\":17,\"type\":\"CODE\"},{\"start\":42,\"end\":45,\"type\":\"CODE\"}]");
        var dynRes = translator.translate("java:S1845", srcDyn, dynFmt, snap);
        assertThat(dynRes).isNotNull();
        assertThat(dynRes.text()).isEqualTo("\"foo\"와(과)의 충돌을 방지하려면 \"FOO\" 필드의 이름을 변경하세요.");
        assertThat(dynRes.remappedFormattings()).hasSize(2);
        assertThat(dynRes.text().substring(dynRes.remappedFormattings().get(0).start(), dynRes.remappedFormattings().get(0).end())).isEqualTo("FOO");
        assertThat(dynRes.text().substring(dynRes.remappedFormattings().get(1).start(), dynRes.remappedFormattings().get(1).end())).isEqualTo("foo");

        var wildTpl = translator.translate("js:S7773", "Prefer `Number.isNaN` over `isNaN`.", null, snap);
        assertThat(wildTpl).isNotNull();
        assertThat(wildTpl.text()).isEqualTo("`isNaN` 대신 `Number.isNaN` 사용을 권장합니다.");

        assertThat(translator.translate("java:S999", "Unknown message", null, snap)).isNull();
    }
}
