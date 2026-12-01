package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.jaeseongs95.sonarkotranslator.transform.AnalysisWarningsPayloadTransformer;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WarningTemplateExtractorTest {

    private final IssueTemplateCompiler compiler = new IssueTemplateCompiler();
    private final WarningTemplateExtractor extractor = new WarningTemplateExtractor(compiler);

    @Test
    void compilesWarningPlaceholdersIncludingMultilineAndIntegers() {
        IssueTemplateSpec single = compiler.compileWarning(
                AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY,
                "Missing '%s' and '%s' properties. You might end up with less precise analysis results."
        );
        assertThat(single.srcTemplate())
                .isEqualTo("Missing '{0}' and '{1}' properties. You might end up with less precise analysis results.");
        assertThat(single.matchRegex()).contains("([^']++)");

        IssueTemplateSpec blame = compiler.compileWarning(
                AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY,
                "Missing blame information for %d %s. Refer to <a href=\"%s\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>."
        );
        assertThat(blame.matchRegex()).contains("(\\d++)").contains("([^\"]++)");
        Matcher bm = Pattern.compile(blame.matchRegex()).matcher(
                "Missing blame information for 9 files. Refer to <a href=\"https://docs.sonarsource.com/scm/\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>."
        );
        assertThat(bm.matches()).isTrue();
        assertThat(bm.group(1)).isEqualTo("9");
        assertThat(bm.group(2)).isEqualTo("files");
        assertThat(bm.group(3)).isEqualTo("https://docs.sonarsource.com/scm/");

        IssueTemplateSpec multiline = compiler.compileWarning(
                AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY,
                "The token will expire on: %s%nAfter this date, it fails.\r\nPlease rotate it."
        );
        assertThat(multiline.srcTemplate()).isEqualTo("The token will expire on: {0}\nAfter this date, it fails.\nPlease rotate it.");
        assertThat(Pattern.compile(multiline.matchRegex()).matcher(
                "The token will expire on: 2026-12-31\r\nAfter this date, it fails.\nPlease rotate it."
        ).matches()).isTrue();

        IssueTemplateSpec bracesIgnored = compiler.compileWarning(
                AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY,
                "Value `{0}` and {{named}} with literal {} braces"
        );
        assertThat(bracesIgnored.srcTemplate()).isEqualTo("Value `{0}` and {1} with literal {} braces");
    }

    @Test
    void curatedCompositeTemplatesMatchAllKnownRealWorldWarnings() {
        List<IssueTemplateSpec> specs = extractor.curatedCompositeTemplates();
        assertThat(specs).hasSize(14);

        List<String> realSamples = List.of(
                "Missing blame information for 1 file. This may lead to some features not working correctly. Please check the analysis logs and refer to <a href=\"https://docs.sonarsource.com/sonarqube-community-build/analyzing-source-code/scm-integration/\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>.",
                "Missing blame information for 9 files. This may lead to some features not working correctly. Please check the analysis logs and refer to <a href=\"https://docs.sonarsource.com/sonarqube-community-build/analyzing-source-code/scm-integration/\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>.",
                "Missing 'sonar.java.binaries' property. You might end up with less precise analysis results.",
                "Missing 'sonar.java.binaries' and 'sonar.java.libraries' properties. You might end up with less precise analysis results.",
                "Some JaCoCo coverage reports could not be matched to any analysed source file. No coverage was imported from them; see the analysis logs for details.",
                "Shallow clone detected during the analysis. Some files will miss SCM information. This will affect features like auto-assignment of issues. Please configure your build to disable shallow clone.",
                "SonarPython detected files that look like test code but 'sonar.tests' is not configured. Rules targeting production code were not executed on these files. Configure 'sonar.tests' in your project properties for a more accurate analysis.",
                "There are problems with file encoding in the source code. Please check the scanner logs for more details.",
                "Your code is analyzed as compatible with Python versions 3.10 through 3.14 by default. You can get a more precise analysis by setting the Python version or version range in your configuration via the parameter \"sonar.python.version\"",
                "No report was found for sonar.python.coverage.reportPaths using pattern D:\\build\\reports\\coverage\\sonar-badges.xml",
                "Could not find ref 'main' in refs/heads, refs/remotes, refs/remotes/upstream or refs/remotes/origin. You may see unexpected issues and changes. Please make sure to fetch this ref before pull request analysis and refer to <a href=\"https://docs.sonarsource.com/scm/\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>",
                "Could not find ref 'main' in refs/heads, refs/remotes, refs/remotes/upstream or refs/remotes/origin. You may see unexpected issues and changes. Please make sure to fetch this ref before pull request analysis",
                "The token used for this analysis will expire on: 2026-12-31\nAfter this date, the token can no longer be used to execute the analysis. Please consider generating a new token and updating it in the locations where it is in use.",
                "Inconsistent symbol data detected on file 'Foo.java'. File source may have been modified while analysis was running.",
                "Inconsistent highlighting data detected on some files (3 in total). File source may have been modified while analysis was running.\n   * Foo.java"
        );

        for (String sample : realSamples) {
            boolean matched = specs.stream().anyMatch(s -> Pattern.compile(s.matchRegex()).matcher(sample).matches());
            assertThat(matched).as("Expected a curated warning template to match: %s", sample).isTrue();
        }
    }

    @Test
    void extractsWarningTemplatesFromSyntheticJarAndFiltersNoise(@TempDir Path tempDir) throws Exception {
        byte[] warnCaller = ClassFile.of().build(ClassDesc.of("org.example.WarnSensor"), cb -> {
            cb.withField("DEFAULT_WARN", ClassDesc.of("java.lang.String"), fb -> fb
                    .withFlags(ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
                    .with(ConstantValueAttribute.of("This feature is deprecated and will be removed soon.")));
            cb.withMethod("execute", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")), ClassFile.ACC_PUBLIC, mb -> mb
                    .withCode(code -> {
                        code.ldc("Debug log for {} should be ignored.");
                        code.pop();
                        code.ldc("SELECT * FROM rules WHERE status = 'READY'");
                        code.pop();
                        code.aconst_null();
                        code.ldc("Unable to import coverage report '%s' due to parse error.");
                        code.invokeinterface(
                                ClassDesc.of("org.sonar.api.notifications.AnalysisWarnings"),
                                "addUnique",
                                MethodTypeDesc.of(ClassDesc.ofDescriptor("V"), ClassDesc.of("java.lang.String"))
                        );
                        code.return_();
                    }));
        });
        byte[] nonCaller = ClassFile.of().build(ClassDesc.of("org.example.Helper"), cb ->
                cb.withMethod("info", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")), ClassFile.ACC_PUBLIC, mb -> mb
                        .withCode(code -> {
                            code.ldc("Unrelated log message that mentions nothing warning related.");
                            code.return_();
                        })));

        Path jar = tempDir.resolve("sonar-test-plugin.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar))) {
            jos.putNextEntry(new JarEntry("org/example/WarnSensor.class"));
            jos.write(warnCaller);
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("org/example/Helper.class"));
            jos.write(nonCaller);
            jos.closeEntry();
            jos.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
            jos.write(new byte[0]);
            jos.closeEntry();
        }

        List<IssueTemplateSpec> specs = extractor.extractFromJar(jar);
        assertThat(specs).extracting(IssueTemplateSpec::ruleKey)
                .containsOnly(AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY);
        assertThat(specs).extracting(IssueTemplateSpec::srcTemplate)
                .containsExactlyInAnyOrder(
                        "This feature is deprecated and will be removed soon.",
                        "Unable to import coverage report '{0}' due to parse error."
                );

        assertThat(WarningTemplateExtractor.looksLikeWarningTemplate(null)).isFalse();
        assertThat(WarningTemplateExtractor.looksLikeWarningTemplate("too short")).isFalse();
        assertThat(WarningTemplateExtractor.looksLikeWarningTemplate("W".repeat(651))).isFalse();
        assertThat(WarningTemplateExtractor.looksLikeWarningTemplate("Debug log with {} placeholder")).isFalse();
        assertThat(WarningTemplateExtractor.looksLikeWarningTemplate("SELECT * FROM users WHERE id = 1")).isFalse();
        assertThat(WarningTemplateExtractor.looksLikeWarningTemplate("INSERT INTO table VALUES ('foo')")).isFalse();
        assertThat(WarningTemplateExtractor.looksLikeWarningTemplate("Property 'foo' set with bar")).isFalse();
        assertThat(WarningTemplateExtractor.looksLikeWarningTemplate("Using pattern **/*.xml for coverage")).isFalse();
        assertThat(WarningTemplateExtractor.looksLikeWarningTemplate("123 456 789 012 345 67890")).isFalse();

        // Class referencing CeTaskMessages with non-warning helper call must yield zero templates
        byte[] ceMentionNoCall = ClassFile.of().build(ClassDesc.of("org.example.NoWarn"), cb ->
                cb.withMethod("noop", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")), ClassFile.ACC_PUBLIC, mb -> mb
                        .withCode(code -> {
                            code.ldc("org/sonar/ce/task/log/CeTaskMessages");
                            code.pop();
                            code.ldc("Valid looking warning text with more than twenty characters.");
                            code.invokevirtual(
                                    ClassDesc.of("java.lang.String"),
                                    "length",
                                    MethodTypeDesc.of(ClassDesc.ofDescriptor("I"))
                            );
                            code.pop();
                            code.return_();
                        })));
        Path noCallJar = tempDir.resolve("no-call.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(noCallJar))) {
            jos.putNextEntry(new JarEntry("org/example/NoWarn.class"));
            jos.write(ceMentionNoCall);
            jos.closeEntry();
        }
        assertThat(extractor.extractFromJar(noCallJar)).isEmpty();

        // Synthetic class testing int constant field, makeConcatWithConstants, List.add miss, and CustomAnalysisWarnings owner
        DirectMethodHandleDesc concatBsm = java.lang.constant.MethodHandleDesc.ofMethod(
                DirectMethodHandleDesc.Kind.STATIC,
                ClassDesc.of("java.lang.invoke.StringConcatFactory"),
                "makeConcatWithConstants",
                MethodTypeDesc.of(
                        ClassDesc.of("java.lang.invoke.CallSite"),
                        ClassDesc.of("java.lang.invoke.MethodHandles$Lookup"),
                        ConstantDescs.CD_String,
                        ClassDesc.of("java.lang.invoke.MethodType"),
                        ConstantDescs.CD_String,
                        ConstantDescs.CD_Object.arrayType()
                )
        );
        byte[] indyWarn = ClassFile.of().build(ClassDesc.of("org.example.IndyWarn"), cb -> {
            cb.withField("INT_CONST", ConstantDescs.CD_int, fb -> fb
                    .withFlags(ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
                    .with(ConstantValueAttribute.of(42)));
            cb.withMethod("report", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")), ClassFile.ACC_PUBLIC, mb -> mb
                    .withCode(code -> {
                        code.ldc("item");
                        code.invokedynamic(DynamicCallSiteDesc.of(
                                concatBsm,
                                "makeConcatWithConstants",
                                MethodTypeDesc.of(ConstantDescs.CD_String, ConstantDescs.CD_String),
                                "Analysis skipped module \u0001 due to missing metadata.",
                                Integer.valueOf(7)
                        ));
                        code.pop();
                        code.aconst_null();
                        code.ldc("dummy");
                        code.invokeinterface(
                                ClassDesc.of("java.util.List"),
                                "add",
                                MethodTypeDesc.of(ConstantDescs.CD_boolean, ConstantDescs.CD_Object)
                        );
                        code.pop();
                        code.aconst_null();
                        code.ldc("Fallback analyzer warning emitted here.");
                        code.invokevirtual(
                                ClassDesc.of("org.example.CustomAnalysisWarnings"),
                                "addWarning",
                                MethodTypeDesc.of(ClassDesc.ofDescriptor("V"), ConstantDescs.CD_String)
                        );
                        code.return_();
                    }));
        });
        List<IssueTemplateSpec> indySpecs = extractor.extractFromClassBytes(indyWarn);
        assertThat(indySpecs).extracting(IssueTemplateSpec::srcTemplate)
                .containsExactlyInAnyOrder(
                        "Analysis skipped module {0} due to missing metadata.",
                        "Fallback analyzer warning emitted here."
                );
    }
}
