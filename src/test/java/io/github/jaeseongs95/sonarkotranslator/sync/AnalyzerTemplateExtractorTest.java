package io.github.jaeseongs95.sonarkotranslator.sync;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnalyzerTemplateExtractorTest {

    private final IssueTemplateCompiler compiler = new IssueTemplateCompiler();
    private final AnalyzerTemplateExtractor extractor = new AnalyzerTemplateExtractor(compiler);

    @Test
    void compilesPlaceholdersAndInfersPluginRepositories() {
        IssueTemplateSpec quoted = compiler.compile("java:S1845", "Rename field \"%s\" to prevent clash with \"%1$s\".");
        assertThat(quoted.srcTemplate()).isEqualTo("Rename field \"{0}\" to prevent clash with \"{1}\".");
        assertThat(quoted.matchRegex()).contains("([^\"]++)");

        IssueTemplateSpec singleQuoted = compiler.compile("py:S100", "Replace '%s' with '%s'%nsoon.");
        assertThat(singleQuoted.matchRegex()).contains("([^']++)");

        IssueTemplateSpec backtickAndCurly = compiler.compile("js:S7773", "Prefer `{{newName}}` over `{0}` in {{scope}}.");
        assertThat(backtickAndCurly.srcTemplate()).isEqualTo("Prefer `{0}` over `{1}` in {2}.");
        assertThat(backtickAndCurly.matchRegex()).contains("([^`]++)").doesNotContain("(.+?)");
        assertThat(IssueTemplateCompiler.isLinearSafeRegex(backtickAndCurly.matchRegex())).isTrue();
        assertThat(java.util.regex.Pattern.compile(backtickAndCurly.matchRegex())
                .matcher("Prefer `a` over `b` in file.ts.").matches()).isTrue();

        assertThat(extractor.inferRepositoryFromJarName(null)).isNull();

        assertThat(extractor.inferRepositoryFromJarName("sonar-java-plugin-8.46.jar")).isEqualTo("java");
        assertThat(extractor.inferRepositoryFromJarName("sonar-kotlin-plugin-3.13.jar")).isEqualTo("kotlin");
        assertThat(extractor.inferRepositoryFromJarName("sonar-python-plugin-5.32.jar")).isEqualTo("python");
        assertThat(extractor.inferRepositoryFromJarName("sonar-php-plugin-4.2.jar")).isEqualTo("php");
        assertThat(extractor.inferRepositoryFromJarName("sonar-xml-plugin-2.19.jar")).isEqualTo("xml");
        assertThat(extractor.inferRepositoryFromJarName("sonar-html-plugin-3.33.jar")).isEqualTo("Web");
        assertThat(extractor.inferRepositoryFromJarName("sonar-text-plugin-2.53.jar")).isEqualTo("secrets");
        assertThat(extractor.inferRepositoryFromJarName("sonar-go-plugin-1.48.jar")).isEqualTo("go");
        assertThat(extractor.inferRepositoryFromJarName("sonar-flex-plugin-2.18.jar")).isEqualTo("flex");
        assertThat(extractor.inferRepositoryFromJarName("sonar-iac-plugin-2.26.jar")).isEqualTo("iac");
        assertThat(extractor.inferRepositoryFromJarName("other-lib.jar")).isNull();

        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage(null)).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("short")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("A".repeat(301))).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("https://example.org/docs/rule")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("line1\nline2 with spaces")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("<p>Html paragraph</p>")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("SELECT * FROM rules")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("org.sonar.java.checks.SampleCheck")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("a.b-c")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("org.sonar.check_1.FooRule")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("pkg.123!bar baz")).isTrue();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("singleword")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("Use foo.bar() instead.")).isTrue();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("Make this field final.")).isTrue();
    }

    @Test
    void extractsRuleTemplatesFromSyntheticPluginJarUsingClassFileApi(@TempDir Path tempDir) throws Exception {
        byte[] sampleCheckBytes = buildSyntheticCheckClass("org/example/SampleRuleCheck", "S9999");
        byte[] preQualifiedCheck = buildSyntheticCheckClass("org/example/PrefixedRuleCheck", "custom:S1");
        byte[] emptyRuleKeyCheck = buildSyntheticCheckClass("org/example/EmptyRuleCheck", " ");
        byte[] helperClassBytes = ClassFile.of().build(ClassDesc.of("org.example.Helper"), cb -> {
        });

        Path javaJar = tempDir.resolve("sonar-java-plugin-1.0.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(javaJar))) {
            writeEntry(jos, "org/example/SampleRuleCheck.class", sampleCheckBytes);
            writeEntry(jos, "org/example/PrefixedRuleCheck.class", preQualifiedCheck);
            writeEntry(jos, "org/example/EmptyRuleCheck.class", emptyRuleKeyCheck);
            writeEntry(jos, "org/example/SampleRuleCheck$InnerCheck.class", sampleCheckBytes);
            writeEntry(jos, "org/example/NoRuleCheck.class", helperClassBytes);
            writeEntry(jos, "org/example/NotACheck.class", sampleCheckBytes);
        }

        List<IssueTemplateSpec> javaSpecs = extractor.extractFromJar(javaJar, "java");
        assertThat(javaSpecs).extracting(IssueTemplateSpec::ruleKey).contains("java:S9999", "custom:S1");
        assertThat(javaSpecs).extracting(IssueTemplateSpec::srcTemplate)
                .contains(
                        "Default field message value.",
                        "Remove this unused variable \"{0}\".",
                        "Refactor \"{0}\" into a helper class."
                );

        Path iacJar = tempDir.resolve("sonar-iac-plugin-1.0.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(iacJar))) {
            writeEntry(jos, "org/sonar/iac/docker/checks/DockerSampleCheck.class", sampleCheckBytes);
            writeEntry(jos, "org/sonar/iac/kubernetes/checks/KubeSampleCheck.class", sampleCheckBytes);
            writeEntry(jos, "org/sonar/iac/terraform/checks/TfSampleCheck.class", sampleCheckBytes);
            writeEntry(jos, "org/sonar/iac/cloudformation/checks/CfSampleCheck.class", sampleCheckBytes);
            writeEntry(jos, "org/sonar/iac/azureresourcemanager/checks/ArmSampleCheck.class", sampleCheckBytes);
            writeEntry(jos, "org/sonar/iac/unknown/OtherCheck.class", sampleCheckBytes);
        }
        List<IssueTemplateSpec> iacSpecs = extractor.extractFromJar(iacJar, "iac");
        assertThat(iacSpecs).extracting(IssueTemplateSpec::ruleKey)
                .contains("docker:S9999", "kubernetes:S9999", "terraform:S9999", "cloudformation:S9999", "azureresourcemanager:S9999");

        // Extra annotation, missing key element, non-String MESSAGE constant, non-sentence standalone literals
        byte[] nonRuleAnnCheck = ClassFile.of().build(ClassDesc.of("org.example.NonRuleCheck"), cb -> {
            cb.with(RuntimeVisibleAnnotationsAttribute.of(
                    Annotation.of(ClassDesc.ofDescriptor("Ljava/lang/Deprecated;")),
                    Annotation.of(ClassDesc.ofDescriptor("Lorg/sonar/check/Rule;"),
                            AnnotationElement.of("name", AnnotationValue.ofString("No key here")))
            ));
        });
        assertThat(extractor.extractFromClassBytes(nonRuleAnnCheck, "java")).isEmpty();

        byte[] edgeBodyCheck = ClassFile.of().build(ClassDesc.of("org.example.EdgeBodyCheck"), cb -> {
            cb.with(RuntimeVisibleAnnotationsAttribute.of(
                    Annotation.of(
                            ClassDesc.ofDescriptor("Lorg/sonar/check/Rule;"),
                            AnnotationElement.of("key", AnnotationValue.ofString("S8888"))
                    )
            ));
            cb.withField("MESSAGE_NUM", ConstantDescs.CD_int, fb -> fb
                    .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
                    .with(ConstantValueAttribute.of(7)));
            cb.withMethod("check", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")), ClassFile.ACC_PUBLIC, mb -> mb
                    .withCode(code -> {
                        code.aload(0);
                        code.invokevirtual(ClassDesc.of("java.lang.Object"), "reportIssue", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")));
                        code.ldc("lowercase sentence with dot.");
                        code.pop();
                        code.ldc("Uppercase without ending");
                        code.pop();
                        code.ldc("Replace old `x` token");
                        code.pop();
                        code.ldc("Drop %s right now");
                        code.pop();
                        code.return_();
                    }));
        });
        List<IssueTemplateSpec> edgeSpecs = extractor.extractFromClassBytes(edgeBodyCheck, "java");
        assertThat(edgeSpecs).extracting(IssueTemplateSpec::srcTemplate)
                .containsExactly("Replace old `x` token", "Drop {0} right now");
    }

    private static byte[] buildSyntheticCheckClass(String internalName, String ruleKey) {
        ClassDesc self = ClassDesc.of(internalName.replace('/', '.'));
        ClassDesc objDesc = ClassDesc.of("java.lang.Object");
        return ClassFile.of().build(self, cb -> {
            cb.with(RuntimeVisibleAnnotationsAttribute.of(
                    Annotation.of(
                            ClassDesc.ofDescriptor("Lorg/sonar/check/Rule;"),
                            AnnotationElement.of("key", AnnotationValue.ofString(ruleKey))
                    )
            ));
            cb.withField("MESSAGE", ClassDesc.of("java.lang.String"), fb -> fb
                    .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
                    .with(ConstantValueAttribute.of("Default field message value.")));
            cb.withField("MSG_ALT", ClassDesc.of("java.lang.String"), fb -> fb
                    .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
                    .with(ConstantValueAttribute.of("Remove unused import statement now.")));
            cb.withField("OTHER", ClassDesc.of("java.lang.String"), fb -> fb
                    .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
                    .with(ConstantValueAttribute.of("Ignored constant text here.")));
            cb.withMethod("check", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")), ClassFile.ACC_PUBLIC, mb -> mb
                    .withCode(code -> {
                        code.ldc("lit1");
                        code.pop();
                        code.ldc("lit2");
                        code.pop();
                        code.ldc("lit3");
                        code.pop();
                        code.ldc("lit4");
                        code.pop();
                        code.ldc("Remove this unused variable \"%s\".");
                        code.invokevirtual(objDesc, "reportIssue", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")));
                        code.ldc("Replace this call with modern API!");
                        code.pop();
                        DirectMethodHandleDesc bsm = java.lang.constant.MethodHandleDesc.ofMethod(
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
                        code.ldc("val");
                        code.invokedynamic(DynamicCallSiteDesc.of(
                                bsm,
                                "makeConcatWithConstants",
                                MethodTypeDesc.of(ConstantDescs.CD_String, ConstantDescs.CD_String),
                                "Refactor \"\u0001\" into a helper class."
                        ));
                        code.pop();
                        code.return_();
                    }));
        });
    }

    private static void writeEntry(JarOutputStream jos, String name, byte[] bytes) throws Exception {
        jos.putNextEntry(new JarEntry(name));
        jos.write(bytes);
        jos.closeEntry();
    }
}
