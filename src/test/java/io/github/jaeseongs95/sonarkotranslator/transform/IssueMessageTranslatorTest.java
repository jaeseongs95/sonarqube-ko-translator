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
import tools.jackson.databind.node.ObjectNode;

class IssueMessageTranslatorTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final IssueMessageTranslator translator = new IssueMessageTranslator();

    @Test
    void translatesExactAndTemplatedMessagesWithFormattingRemapAndFlowSupport() throws Exception {
        CacheSnapshot snap = new CacheSnapshot(
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(
                        new IssueMsgKey("java:S9428", "Make this MessageDigest a local variable."),
                        "이 MessageDigest를 지역 변수로 만드세요.",
                        new IssueMsgKey("java:SAME", "Same text"),
                        "Same text",
                        new IssueMsgKey("java:DUP", "Repeat X and X here."),
                        "Repeat Y then X and X.",
                        new IssueMsgKey("java:BLANK", "Blank exact."),
                        "   ",
                        new IssueMsgKey("*", "Generic static message."),
                        "일반 정적 메시지입니다."
                ),
                Map.of(
                        "java:EMPTY", List.of(),
                        "java:S1845", List.of(
                                new CompiledIssueTemplate(
                                        "java:S1845",
                                        Pattern.compile("^Rename field \"([^\"]++)\" to prevent clash with \"([^\"]++)\"\\.$"),
                                        "\"$2\"와(과)의 충돌을 방지하려면 \"$1\" 필드의 이름을 변경하세요.",
                                        50
                                )
                        ),
                        "java:EDGE", List.of(
                                new CompiledIssueTemplate(
                                        "java:EDGE",
                                        Pattern.compile("^Check ([^ ]++) vs ([^ ]++)$"),
                                        "확인 $1 / $0 / $99 / $x / $1$",
                                        50
                                )
                        ),
                        "java:OPT10", List.of(
                                new CompiledIssueTemplate(
                                        "java:OPT10",
                                        Pattern.compile("^Opt ([^ ]++)(?: ([^ ]++))?$"),
                                        "결과 $1 $2 $10",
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
        assertThat(translator.translate("java:S9428", "   ", null, snap)).isNull();
        assertThat(translator.translate("java:S9428", "Make this MessageDigest a local variable.", null, null)).isNull();
        assertThat(translator.translate("java:S9428", "Make this MessageDigest a local variable.", null, CacheSnapshot.EMPTY)).isNull();
        assertThat(translator.translate(null, "Generic static message.", null, snap).text()).isEqualTo("일반 정적 메시지입니다.");
        assertThat(translator.translate("*", "Generic static message.", null, snap).text()).isEqualTo("일반 정적 메시지입니다.");
        assertThat(translator.translate("*", "Prefer `a` over `b`.", null, snap).text()).isEqualTo("`b` 대신 `a` 사용을 권장합니다.");
        assertThat(translator.translate("java:S1845", "A".repeat(IssueMessageTranslator.MAX_TEMPLATE_MESSAGE_LENGTH + 1), null, snap)).isNull();

        ArrayNode exactFmt = (ArrayNode) mapper.readTree(
                "[{\"start\":10,\"end\":23,\"type\":\"CODE\"},{\"start\":-1,\"end\":2,\"type\":\"CODE\"},{\"start\":2,\"end\":2,\"type\":\"CODE\"},{\"start\":999,\"end\":1005,\"type\":\"CODE\"},{\"start\":1,\"end\":2,\"type\":\"\"}]");
        var exactRes = translator.translate("java:S9428", "Make this MessageDigest a local variable.", exactFmt, snap);
        assertThat(exactRes).isNotNull();
        assertThat(exactRes.text()).isEqualTo("이 MessageDigest를 지역 변수로 만드세요.");
        assertThat(exactRes.remappedFormattings()).hasSize(1);
        assertThat(exactRes.remappedFormattings().get(0).start()).isEqualTo(exactRes.text().indexOf("MessageDigest"));

        // Wrap-around indexOf and usedGroups fallback
        ArrayNode dupFmt = (ArrayNode) mapper.readTree("[{\"start\":13,\"end\":14,\"type\":\"CODE\"},{\"start\":7,\"end\":8,\"type\":\"CODE\"}]");
        var dupRes = translator.translate("java:DUP", "Repeat X and X here.", dupFmt, snap);
        assertThat(dupRes.remappedFormattings()).hasSize(2);

        String srcDyn = "Rename field \"FOO\" to prevent clash with \"foo\".";
        ArrayNode dynFmt = (ArrayNode) mapper.readTree("[{\"start\":14,\"end\":17,\"type\":\"CODE\"},{\"start\":14,\"end\":17,\"type\":\"CODE\"},{\"start\":42,\"end\":45,\"type\":\"CODE\"}]");
        var dynRes = translator.translate("java:S1845", srcDyn, dynFmt, snap);
        assertThat(dynRes).isNotNull();
        assertThat(dynRes.text()).isEqualTo("\"foo\"와(과)의 충돌을 방지하려면 \"FOO\" 필드의 이름을 변경하세요.");
        assertThat(dynRes.remappedFormattings()).hasSize(3);

        var edgeRes = translator.translate("java:EDGE", "Check alpha vs beta", null, snap);
        assertThat(edgeRes.text()).isEqualTo("확인 alpha / $0 / $99 / $x / alpha$");

        // applyMessageField & translateFlows branches
        ObjectNode node = (ObjectNode) mapper.readTree("{\"msg\":\"\",\"same\":\"Same text\"}");
        assertThat(translator.applyMessageField(node, "missing", "fmt", "java:S9428", snap)).isFalse();
        assertThat(translator.applyMessageField(node, "msg", "fmt", "java:S9428", snap)).isFalse();
        assertThat(translator.applyMessageField(node, "same", "fmt", "java:SAME", snap)).isFalse();
        assertThat(translator.translateFlows(node, "java:S9428", snap)).isFalse();

        ObjectNode flowParent = (ObjectNode) mapper.readTree("""
                {"flows":["bad",{"locations":["bad",{"msg":"Make this MessageDigest a local variable.","msgFormattings":[{"start":10,"end":23,"type":"CODE"}]}]}]}
                """);
        assertThat(translator.translateFlows(flowParent, "java:S9428", snap)).isTrue();
        assertThat(flowParent.get("flows").get(1).get("locations").get(1).get("msg").asString())
                .isEqualTo("이 MessageDigest를 지역 변수로 만드세요.");

        // Unmatched message (>4096 chars and normal length), wildcard/blank exact/empty-list/optional-group fallbacks
        assertThat(translator.translate("java:S1845", "Unmatched short message", null, snap)).isNull();
        assertThat(translator.translate("java:EMPTY", "Unmatched empty list", null, snap)).isNull();
        assertThat(translator.translate("java:BLANK", "Blank exact.", null, snap)).isNull();
        assertThat(translator.translate("*", "Unmatched wildcard", null, snap)).isNull();
        assertThat(translator.translate(null, "Missing everywhere", null, snap)).isNull();
        assertThat(translator.translate("java:S1845", "A".repeat(IssueMessageTranslator.MAX_TEMPLATE_MESSAGE_LENGTH + 5), null, snap)).isNull();

        ArrayNode optFmt = (ArrayNode) mapper.readTree("[{\"start\":0,\"end\":6,\"type\":\"CODE\"},{\"start\":4,\"end\":7,\"type\":\"CODE\"}]");
        var optRes = translator.translate("java:OPT10", "Opt foo", optFmt, snap);
        assertThat(optRes.text()).isEqualTo("결과 foo  $10");
        assertThat(optRes.remappedFormattings()).hasSize(1);
    }
}
