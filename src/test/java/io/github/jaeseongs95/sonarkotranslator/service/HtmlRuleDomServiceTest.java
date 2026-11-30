package io.github.jaeseongs95.sonarkotranslator.service;

import io.github.jaeseongs95.sonarkotranslator.service.HtmlRuleDomService.SegmentItem;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class HtmlRuleDomServiceTest {

    private final HtmlRuleDomService service = new HtmlRuleDomService();

    @Test
    void extractAndReconstructPreservesInlineCodeAndTranslatesPreComments() {
        String html = """
                <p>To reference the current class instance the keyword <code>$this</code> can be used.</p>
                <p>See the <a href="https://example.org/docs">official manual</a> for details.</p>
                <pre data-diff-id="1" data-diff-type="noncompliant">
                class Foo {
                  public static function bar() {
                    return $this->val; // Noncompliant: not available here
                  }
                }
                </pre>
                <pre data-diff-id="1" data-diff-type="compliant">
                class Foo {
                  public function bar() {
                    return $this->val; // Compliant
                  }
                }
                </pre>""";

        List<SegmentItem> segments = service.extractFromHtml(html, "php");
        assertThat(segments).extracting(SegmentItem::kind)
                .contains("body", "comment");
        assertThat(segments).extracting(SegmentItem::text)
                .contains(
                        "To reference the current class instance the keyword `$this` can be used.",
                        "See the «T0»official manual«/T0» for details.",
                        "Noncompliant: not available here",
                        "Compliant"
                );

        Map<String, String> koMap = new HashMap<>();
        koMap.put(
                HtmlRuleDomService.segmentId("body", "To reference the current class instance the keyword `$this` can be used."),
                "현재 클래스 인스턴스를 참조할 때 `$this` 키워드를 사용할 수 있습니다."
        );
        koMap.put(
                HtmlRuleDomService.segmentId("body", "See the «T0»official manual«/T0» for details."),
                "자세한 내용은 «T0»공식 매뉴얼«/T0»을 확인하세요."
        );
        koMap.put(HtmlRuleDomService.segmentId("comment", "Noncompliant: not available here"), "비준수: 여기서는 사용할 수 없습니다");
        koMap.put(HtmlRuleDomService.segmentId("comment", "Compliant"), "준수");

        String rebuilt = service.reconstructHtml(html, "php", koMap);
        assertThat(rebuilt)
                .contains("현재 클래스 인스턴스를 참조할 때 <code>$this</code> 키워드를 사용할 수 있습니다.")
                .contains("<a href=\"https://example.org/docs\">공식 매뉴얼</a>")
                .contains("return $this-&gt;val; // 비준수: 여기서는 사용할 수 없습니다")
                .contains("return $this-&gt;val; // 준수")
                .contains("public static function bar()");

        String pre0Text = org.jsoup.Jsoup.parseBodyFragment(rebuilt).select("pre").get(0).wholeText();
        assertThat(pre0Text).contains("return $this->val; // 비준수: 여기서는 사용할 수 없습니다");
    }

    @Test
    void extractsPythonAndJavaMultilineCommentsAccurately() {
        String pyHtml = """
                <pre>
                #!/usr/bin/env python3
                # Noncompliant: unused assignment
                x = 1
                </pre>""";
        List<SegmentItem> pySegs = service.extractFromHtml(pyHtml, "py");
        assertThat(pySegs).extracting(SegmentItem::text)
                .containsExactly("Noncompliant: unused assignment");

        String javaHtml = """
                <pre>
                /* Multiline explanation here */
                int a = 0; // Noncompliant
                </pre>""";
        List<SegmentItem> javaSegs = service.extractFromHtml(javaHtml, "java");
        assertThat(javaSegs).extracting(SegmentItem::text)
                .contains("Multiline explanation here", "Noncompliant");
    }
}
