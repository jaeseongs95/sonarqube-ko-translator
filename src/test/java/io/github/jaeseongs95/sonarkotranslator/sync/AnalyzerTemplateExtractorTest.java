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
        assertThat(backtickAndCurly.matchRegex()).contains("([^`]++)").contains("(.+?)");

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
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("https://example.org/docs/rule")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("org.sonar.java.checks.SampleCheck")).isFalse();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("Use foo.bar() instead.")).isTrue();
        assertThat(AnalyzerTemplateExtractor.looksLikeIssueMessage("Make this field final.")).isTrue();
    }

    @Test
    void extractsRuleTemplatesFromSyntheticPluginJarUsingClassFileApi(@TempDir Path tempDir) throws Exception {
        byte[] sampleCheckBytes = buildSyntheticCheckClass("org/example/SampleRuleCheck", "S9999");
        byte[] helperClassBytes = ClassFile.of().build(ClassDesc.of("org.example.Helper"), cb -> {
        });

        Path javaJar = tempDir.resolve("sonar-java-plugin-1.0.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(javaJar))) {
            writeEntry(jos, "org/example/SampleRuleCheck.class", sampleCheckBytes);
            writeEntry(jos, "org/example/SampleRuleCheck$InnerCheck.class", sampleCheckBytes);
            writeEntry(jos, "org/example/NoRuleCheck.class", helperClassBytes);
            writeEntry(jos, "org/example/NotACheck.class", sampleCheckBytes);
        }

        List<IssueTemplateSpec> javaSpecs = extractor.extractFromJar(javaJar, "java");
        assertThat(javaSpecs).extracting(IssueTemplateSpec::ruleKey).containsOnly("java:S9999");
        assertThat(javaSpecs).extracting(IssueTemplateSpec::srcTemplate)
                .contains("Default field message value.", "Remove this unused variable \"{0}\".");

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
            cb.withMethod("check", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")), ClassFile.ACC_PUBLIC, mb -> mb
                    .withCode(code -> {
                        code.ldc("Remove this unused variable \"%s\".");
                        code.invokevirtual(objDesc, "reportIssue", MethodTypeDesc.of(ClassDesc.ofDescriptor("V")));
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
