package io.github.jaeseongs95.sonarkotranslator.dom;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HtmlRuleDomServiceTest {

    private final RSyntaxCodeCommentProcessor commentProcessor = new RSyntaxCodeCommentProcessor();
    private final HtmlRuleDomService service = new HtmlRuleDomService(commentProcessor);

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

        HtmlRuleDomService defaultCtorService = new HtmlRuleDomService();
        List<SegmentItem> segments = defaultCtorService.extractFromHtml(html, "php");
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
    }

    @Test
    void handlesComplexInlineElementsLooseTextAndFallbackCases() {
        assertThat(service.extractFromHtml(null, "java")).isEmpty();
        assertThat(service.extractFromHtml("12345", "java")).isEmpty();
        assertThat(service.reconstructHtml("", "java", Map.of())).isEmpty();

        String html = """
                <div>Outer loose text before<p>Line with <br>break and <a href="https://example.org">https://example.org</a> and <code class="x">val</code> and `tick`</p></div>
                <p>Nested breaker<div>Inner paragraph text</div></p>
                <p>Nested inline <span><strong>Bold</strong> and <code>c</code></span> with <em>italic</em> and <kbd>Enter</kbd></p>
                <p>Restore extra backtick <code>alpha</code> and <img></p>
                <p>Rollback missing empty <code>a</code> and <br/></p>
                <p>Rollback missing wrapper <a href="/x">link text</a></p>
                <p>Keep untouched when markers vanish <code>foo</code></p>""";
        List<SegmentItem> segs = service.extractFromHtml(html, "java");
        assertThat(segs).extracting(SegmentItem::text).contains("Outer loose text before");

        Map<String, String> koMap = new HashMap<>();
        koMap.put(HtmlRuleDomService.segmentId("body", "Outer loose text before"), "바깥쪽 일반 텍스트");
        for (SegmentItem seg : segs) {
            if (seg.text().contains("Line with")) {
                koMap.put(seg.id(), seg.text().replace("Line with", "수정된 줄").replace("and", "및"));
            } else if (seg.text().contains("Restore extra backtick")) {
                koMap.put(seg.id(), seg.text().replace("Restore extra backtick", "추가 `beta` 백틱 복원"));
            } else if (seg.text().contains("Rollback missing empty")) {
                koMap.put(seg.id(), "빈 요소 누락");
            } else if (seg.text().contains("Rollback missing wrapper")) {
                koMap.put(seg.id(), "래퍼 누락");
            } else if (seg.text().contains("Keep untouched")) {
                koMap.put(seg.id(), "마커 손실 번역");
            }
        }
        String rebuilt = service.reconstructHtml(html, "java", koMap);
        assertThat(rebuilt)
                .contains("바깥쪽 일반 텍스트")
                .contains("수정된 줄")
                .contains("추가 <code>beta</code> 백틱 복원")
                .contains("Keep untouched when markers vanish <code>foo</code>");
    }

    @Test
    void extractsAndReconstructsCommentsAcrossLanguages() {
        List<String> langs = List.of(
                "java", "js", "ts", "kotlin", "php", "py", "ipynb", "cs", "go",
                "vbnet", "flex", "css", "web", "xml", "docker", "kubernetes",
                "cloudformation", "terraform", "azureresourcemanager", "secrets", "text", "unknown"
        );
        for (String lang : langs) {
            assertThat(commentProcessor.mapSyntaxStyle(lang)).isNotBlank();
        }
        assertThat(commentProcessor.mapSyntaxStyle(null)).isNotBlank();

        String multiHtml = """
                <pre>
                #!/usr/bin/env python3
                # https://example.org
                # Noncompliant: unused assignment
                x = 1
                </pre>""";
        List<SegmentItem> pySegs = service.extractFromHtml(multiHtml, "py");
        assertThat(pySegs).extracting(SegmentItem::text).containsExactly("Noncompliant: unused assignment");

        String xmlHtml = "<pre>&lt;!-- Bad tag --&gt;\n&lt;div/&gt;</pre>";
        List<SegmentItem> xmlSegs = service.extractFromHtml(xmlHtml, "xml");
        assertThat(xmlSegs).extracting(SegmentItem::text).contains("Bad tag");

        String tfHtml = "<pre>// HCL slash comment\nresource \"a\" \"b\" {}</pre>";
        List<SegmentItem> tfSegs = service.extractFromHtml(tfHtml, "terraform");
        assertThat(tfSegs).extracting(SegmentItem::text).contains("HCL slash comment");

        String emptyPre = "<pre>   </pre><p>Plain</p>";
        assertThat(service.extractFromHtml(emptyPre, "java")).hasSize(1);
        assertThat(service.reconstructHtml("12345", "java", Map.of())).isEqualTo("12345");

        String docHtml = """
                <pre>
                /* Block one line */
                /**
                 * Multi line javadoc
                 */
                /// Triple slash doc
                int x; /* first */ int y; // second
                int z; // Leave untranslated
                </pre>""";
        List<SegmentItem> docSegs = service.extractFromHtml(docHtml, "java");
        assertThat(docSegs).extracting(SegmentItem::text)
                .contains("Block one line", "* Multi line javadoc", "Triple slash doc", "first", "second");
        Map<String, String> ko = Map.of(
                HtmlRuleDomService.segmentId("comment", "* Multi line javadoc"), "여러 줄 설명",
                HtmlRuleDomService.segmentId("comment", "first"), "첫째",
                HtmlRuleDomService.segmentId("comment", "second"), "둘째"
        );
        String rebuiltDoc = service.reconstructHtml(docHtml, "java", ko);
        assertThat(rebuiltDoc).contains("여러 줄 설명").contains("첫째").contains("둘째").contains("// Leave untranslated");

        String sqlHtml = "<pre>-- SQL rule comment\nSELECT 1;</pre>";
        assertThat(service.extractFromHtml(sqlHtml, "sql")).isEmpty();
        assertThat(service.extractFromHtml("<pre>// Go comment\nfunc main(){}</pre>", "go"))
                .extracting(SegmentItem::text).contains("Go comment");

        // PHP snippet with explicit <?php and empty/blank/non-matching comment branches
        assertThat(commentProcessor.extractCommentSpans(null, "java")).isEmpty();
        assertThat(commentProcessor.extractCommentSpans("   ", "java")).isEmpty();
        assertThat(service.extractFromHtml("<pre>&lt;?php\n// PHP explicit comment\n?&gt;</pre>", "php"))
                .extracting(SegmentItem::text).contains("PHP explicit comment");
        assertThat(service.extractFromHtml("<p>  <code>onlyCode</code>  </p><p>Plain `tick` with <code>c</code></p>", "java"))
                .extracting(SegmentItem::text).contains("Plain `tick` with «E0»");

        // Direct text node fallback when markers are missing in translation and blank/protected cases
        String fallbackHtml = "<p>Direct alpha text <br> next</p>"
                + "<div><span>---</span>123<a href=\"/x\"><code>a</code></a><a href=\"/y\">   </a></div>"
                + "<p>Link <a href=\"/z\">inside</a> and <code>nested <b>tag</b></code></p>"
                + "<p>   </p>";
        Map<String, String> fallbackKo = Map.of(
                HtmlRuleDomService.segmentId("body", "Direct alpha text «E0» next"), "누락된 마커",
                HtmlRuleDomService.segmentId("body", "Direct alpha text"), "직접 알파 텍스트",
                HtmlRuleDomService.segmentId("body", "next"), "   "
        );
        assertThat(service.reconstructHtml(fallbackHtml, "java", fallbackKo))
                .contains("직접 알파 텍스트<br>");

        assertThat(commentProcessor.replaceComments("// Keep untranslated line\n", "java", Map.of()))
                .isEqualTo("// Keep untranslated line\n");
        assertThat(commentProcessor.extractCommentSpans("   ", "php")).isEmpty();

        // Trailing block close delimiter on separate line and trailing loose text
        String trailingCloseCode = "<pre>/*\nMulti-line body\n   Still body */\nint a = 1; // 123</pre><div>\n  Loose tail text  \n</div>";
        assertThat(service.extractFromHtml(trailingCloseCode, "java"))
                .extracting(SegmentItem::text).contains("Loose tail text");
        assertThat(service.reconstructHtml(trailingCloseCode, "java", Map.of(
                HtmlRuleDomService.segmentId("body", "Loose tail text"), "느슨한 꼬리 텍스트"
        ))).contains("\n  느슨한 꼬리 텍스트  \n");
    }
}
