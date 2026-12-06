package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class IssueTemplateCompilerTest {

    private final IssueTemplateCompiler compiler = new IssueTemplateCompiler();

    @Test
    void collapsesAdjacentPlaceholdersAndCompilesLinearPossessiveRegexes() {
        IssueTemplateSpec collapsed = compiler.compile(
                "php:S1996",
                "There are {0}{1}{2}in this file; move all but one of them to other files."
        );
        assertThat(collapsed.srcTemplate())
                .isEqualTo("There are {0}in this file; move all but one of them to other files.");
        assertThat(collapsed.matchRegex()).doesNotContain("(.+?)");
        assertThat(IssueTemplateCompiler.isLinearSafeRegex(collapsed.matchRegex())).isTrue();

        Pattern compiled = Pattern.compile(collapsed.matchRegex());
        Matcher valid = compiled.matcher("There are 3 classes in this file; move all but one of them to other files.");
        assertThat(valid.matches()).isTrue();
        assertThat(valid.group(1)).isEqualTo("3 classes ");

        long t0 = System.nanoTime();
        String adversarial = "There are " + "X ".repeat(1000) + "unmatched";
        assertThat(compiled.matcher(adversarial).matches()).isFalse();
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
        assertThat(elapsedMs).isLessThan(50L);
    }

    @Test
    void validatesIsLinearSafeRegexBranches() {
        assertThat(IssueTemplateCompiler.isLinearSafeRegex(null)).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("   ")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^(a+)+$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^(\\S+?)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^([\\s\\S]+?)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^(?:.+?)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^(a|aa)+$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^([a-z]+)*$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^Prefix (.+?) suffix$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^Prefix (.*?) suffix$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^Prefix (.+) suffix$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^Prefix (.*) suffix$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^((?:(?!(a+)+).)++)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^([^a]+)([^a]+)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^(\\d++)\\1$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^(.{1,50})+$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^\\Qunclosed literal")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^Tail placeholder %s")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("[invalid(")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^a+$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^([^\\q]++)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^([^[]++)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^([^]++)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^((?:(?!).)++)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^((?:(?!\\Qunclosed).)++)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^((?:(?!\\Runclosed)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^\\R")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^abc\\$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^([^abc$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^([^\\$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^((?:(?!\\Qabc\\E)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^((?:(?!\\\\Ea+).)++)$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^((?:(?!\\Q\\E\\\\E\\Q\\E).)++)$")).isTrue();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^\\Qabc\\E\\Qunclosed$")).isFalse();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^abc\\R$")).isTrue();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^\\Q(.+?)\\E (\\d++)$")).isTrue();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^Prefix \\Q(.+?)\\E$")).isTrue();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("(?s)^\\QLine 1\\E\\R([^\\r\\n]++)\\R\\QLine 3\\E$")).isTrue();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex(
                "^\\QReplace \\E((?:(?!\\Q with \\E).)++)\\Q with \\E((?:(?!\\Q.\\E$).)++)\\Q.\\E$")).isTrue();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^\\QDocument \\E(.++)$")).isTrue();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^\\QPick \\E([^\\]\\\\]++)\\Q]\\E$")).isTrue();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^Make this MessageDigest a local variable\\.$")).isTrue();
        assertThat(IssueTemplateCompiler.isLinearSafeRegex("^Tail placeholder %s$")).isTrue();
    }

    @Test
    void handlesSpecialDelimiterCharsTailAndDigitsMergeInCompiledRegex() {
        IssueTemplateSpec spec = compiler.compile("java:S1", "Replace %s]with %s-and %s^end and %s[opt.");
        Pattern p = Pattern.compile(spec.matchRegex());
        Matcher m = p.matcher("Replace alpha]with beta-and gamma^end and delta[opt.");
        assertThat(m.matches()).isTrue();
        assertThat(m.group(1)).isEqualTo("alpha");
        assertThat(m.group(2)).isEqualTo("beta");
        assertThat(m.group(3)).isEqualTo("gamma");
        assertThat(m.group(4)).isEqualTo("delta");

        IssueTemplateSpec tail = compiler.compile("java:TAIL", "Document %s");
        assertThat(tail.matchRegex()).endsWith("(.++)$");
        Matcher tm = Pattern.compile(tail.matchRegex()).matcher("Document anything here");
        assertThat(tm.matches()).isTrue();
        assertThat(tm.group(1)).isEqualTo("anything here");

        IssueTemplateSpec digitsMerge = compiler.compile("java:DM", "Found %d%d items.");
        assertThat(digitsMerge.matchRegex()).contains("(\\d++)");
        IssueTemplateSpec mixedMerge = compiler.compile("java:MM", "Found %d%s items.");
        assertThat(mixedMerge.matchRegex()).doesNotContain("(\\d++)");

        // Unmatched quotes and backslash delimiter escape + prefix placeholder
        IssueTemplateSpec backslashAndUnmatchedQuotes = compiler.compile(
                "java:Q1",
                "%s\\%s with \"%s unmatched '%s and `%s end."
        );
        assertThat(backslashAndUnmatchedQuotes.matchRegex())
                .contains("([^\\\\]++)")
                .doesNotContain("([^\"]++)");

        IssueTemplateSpec charClassEscapes = compiler.compile(
                "java:CC",
                "Pick %s]%s[%s-%s^%s end."
        );
        Matcher ccm = Pattern.compile(charClassEscapes.matchRegex()).matcher("Pick a]b[c-d^e end.");
        assertThat(ccm.matches()).isTrue();
        assertThat(ccm.group(1)).isEqualTo("a");
        assertThat(ccm.group(4)).isEqualTo("d");
        assertThat(ccm.group(5)).isEqualTo("e");

        // Multi-line warning middle literal followed by another placeholder and inline newline stopLit
        IssueTemplateSpec multiMiddle = compiler.compileWarning(
                "__analysis_warning__",
                "Line one %s\nline two before %s mid\nnext %s end."
        );
        Matcher mm = Pattern.compile(multiMiddle.matchRegex())
                .matcher("Line one alpha\nline two before beta mid\nnext gamma end.");
        assertThat(mm.matches()).isTrue();
        assertThat(mm.group(1)).isEqualTo("alpha");
        assertThat(mm.group(2)).isEqualTo("beta");
        assertThat(mm.group(3)).isEqualTo("gamma");

        IssueTemplateSpec quotedEndEscape = compiler.compile("java:SE1", "Replace %s with \\E and %s\\E end.");
        assertThat(IssueTemplateCompiler.isLinearSafeRegex(quotedEndEscape.matchRegex())).isTrue();
        Pattern qePattern = Pattern.compile(quotedEndEscape.matchRegex());
        Matcher qem = qePattern.matcher("Replace alpha with \\E and beta\\E end.");
        assertThat(qem.matches()).isTrue();
        assertThat(qem.group(1)).isEqualTo("alpha");
        assertThat(qem.group(2)).isEqualTo("beta");
        long t0 = System.nanoTime();
        assertThat(qePattern.matcher("Replace " + "X".repeat(1000) + " unmatched").matches()).isFalse();
        assertThat((System.nanoTime() - t0) / 1_000_000L).isLessThan(50L);

        IssueTemplateSpec warningEndEscape = compiler.compileWarning(
                "__analysis_warning__",
                "Header %s\\E\nTail %s\\E"
        );
        assertThat(IssueTemplateCompiler.isLinearSafeRegex(warningEndEscape.matchRegex())).isTrue();
        Matcher wem = Pattern.compile(warningEndEscape.matchRegex()).matcher("Header alpha\\E\r\nTail beta\\E");
        assertThat(wem.matches()).isTrue();
        assertThat(wem.group(1)).isEqualTo("alpha");
        assertThat(wem.group(2)).isEqualTo("beta");
    }

    @Test
    void allSeedTemplatesAreLinearSafeAndRejectAdversarialInputsInLinearTime() throws Exception {
        Path seedPath = Path.of("seed/issue_msg_template_ko.jsonl.gz");
        assertThat(seedPath).exists();
        ObjectMapper mapper = new ObjectMapper();
        Set<String> distinctRules = new HashSet<>();
        int rowCount = 0;
        String adversarial = "A".repeat(2000) + "!";

        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(seedPath)), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode node = mapper.readTree(line);
                String ruleKey = node.get("rule_key").asString();
                String rx = node.get("match_regex").asString();
                distinctRules.add(ruleKey);
                rowCount++;
                assertThat(IssueTemplateCompiler.isLinearSafeRegex(rx))
                        .as("Template for %s must be linear-safe", ruleKey)
                        .isTrue();
                assertThat(Pattern.compile(rx).matcher(adversarial).matches()).isFalse();
            }
        }
        assertThat(rowCount).isEqualTo(2944);
        assertThat(distinctRules).hasSize(1840);
    }
}
