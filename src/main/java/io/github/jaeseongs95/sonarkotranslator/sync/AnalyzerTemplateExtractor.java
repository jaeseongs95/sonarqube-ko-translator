package io.github.jaeseongs95.sonarkotranslator.sync;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Extracts rule issue message templates from SonarQube analyzer plugin JARs
 * using JDK standard {@link ClassFile} (Java 25) bytecode inspection.
 */
@Component
public class AnalyzerTemplateExtractor {

    private static final String RULE_ANNOTATION_DESC = "Lorg/sonar/check/Rule;";
    private static final Set<String> REPORT_METHODS = Set.of(
            "reportIssue", "addIssue", "addMessage", "createIssue", "report", "format", "formatted", "newIssue"
    );
    private static final Pattern HAS_SPACE_AND_WORDS = Pattern.compile("[A-Za-z]{2,}+\\s++[A-Za-z]{2,}+");
    private static final Map<String, String> JAR_REPO_PREFIXES = Map.of(
            "sonar-java-plugin", "java",
            "sonar-kotlin-plugin", "kotlin",
            "sonar-python-plugin", "python",
            "sonar-php-plugin", "php",
            "sonar-xml-plugin", "xml",
            "sonar-html-plugin", "Web",
            "sonar-text-plugin", "secrets",
            "sonar-go-plugin", "go",
            "sonar-flex-plugin", "flex",
            "sonar-iac-plugin", "iac"
    );
    private static final Map<String, String> IAC_SUBREPO_MARKERS = Map.of(
            "/docker/", "docker",
            "/kubernetes/", "kubernetes",
            "/terraform/", "terraform",
            "/cloudformation/", "cloudformation",
            "/azureresource", "azureresourcemanager"
    );

    private final IssueTemplateCompiler compiler;

    public AnalyzerTemplateExtractor(IssueTemplateCompiler compiler) {
        this.compiler = compiler;
    }

    public String inferRepositoryFromJarName(String jarFileName) {
        if (jarFileName == null) {
            return null;
        }
        String lower = jarFileName.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> entry : JAR_REPO_PREFIXES.entrySet()) {
            if (lower.startsWith(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    public List<IssueTemplateSpec> extractFromJar(Path jarPath, String repoKey) throws Exception {
        return extractFromJar(jarPath, repoKey, BoundedJarReader.pluginScanBudget());
    }

    List<IssueTemplateSpec> extractFromJar(
            Path jarPath,
            String repoKey,
            BoundedJarReader.DecompressionBudget budget
    ) throws Exception {
        Map<String, IssueTemplateSpec> dedup = new LinkedHashMap<>();
        JarClassScanner.scanClassEntries(
                jarPath,
                name -> name.endsWith("Check.class") && !name.contains("$"),
                (name, classBytes) -> {
                    String resolvedRepo = resolveClassRepo(repoKey, name);
                    if (resolvedRepo == null) {
                        return;
                    }
                    for (IssueTemplateSpec spec : extractFromClassBytes(classBytes, resolvedRepo)) {
                        dedup.putIfAbsent(spec.ruleKey() + "\0" + spec.srcTemplate(), spec);
                    }
                },
                budget
        );
        return new ArrayList<>(dedup.values());
    }

    List<IssueTemplateSpec> extractFromClassBytes(byte[] classBytes, String repoKey) {
        ClassModel cm = ClassFile.of().parse(classBytes);
        String ruleKey = extractRuleKey(cm);
        if (ruleKey == null || ruleKey.isBlank()) {
            return List.of();
        }
        String fullRuleKey = ruleKey.contains(":") ? ruleKey : repoKey + ":" + ruleKey;

        List<String> candidates = new ArrayList<>();
        for (FieldModel fm : cm.fields()) {
            String fn = fm.fieldName().stringValue();
            if (fn.contains("MESSAGE") || fn.contains("MSG")) {
                fm.findAttribute(Attributes.constantValue()).ifPresent(cv -> extractConstantText(cv, candidates));
            }
        }

        for (MethodModel mm : cm.methods()) {
            mm.findAttribute(Attributes.code()).ifPresent(code -> collectFromCode(code, candidates));
        }

        List<IssueTemplateSpec> out = new ArrayList<>();
        for (String raw : candidates) {
            if (looksLikeIssueMessage(raw)) {
                out.add(compiler.compile(fullRuleKey, raw));
            }
        }
        return out;
    }

    private static void extractConstantText(ConstantValueAttribute cv, List<String> out) {
        if (cv.constant() instanceof StringEntry se) {
            out.add(se.stringValue());
        }
    }

    private static void collectFromCode(CodeAttribute code, List<String> candidates) {
        List<String> recentLiterals = new ArrayList<>(4);
        for (CodeElement el : code.elementList()) {
            if (el instanceof LoadConstantInstruction ldc && ldc.constantEntry() instanceof StringEntry se) {
                String lit = se.stringValue();
                if (recentLiterals.size() >= 4) {
                    recentLiterals.removeFirst();
                }
                recentLiterals.add(lit);
                if (looksLikeStandaloneSentence(lit)) {
                    candidates.add(lit);
                }
            } else if (el instanceof InvokeDynamicInstruction indy
                    && "makeConcatWithConstants".equals(indy.name().stringValue())) {
                for (var bsmArg : indy.bootstrapArgs()) {
                    if (bsmArg instanceof String recipeRaw) {
                        String recipe = recipeRaw.replace("\u0001", "%s");
                        if (looksLikeIssueMessage(recipe)) {
                            candidates.add(recipe);
                        }
                    }
                }
            } else if (el instanceof InvokeInstruction inv
                    && REPORT_METHODS.contains(inv.name().stringValue())
                    && !recentLiterals.isEmpty()) {
                candidates.addAll(recentLiterals);
                recentLiterals.clear();
            }
        }
    }

    private static String extractRuleKey(ClassModel cm) {
        var attrOpt = cm.findAttribute(Attributes.runtimeVisibleAnnotations());
        if (attrOpt.isEmpty()) {
            return null;
        }
        RuntimeVisibleAnnotationsAttribute attr = attrOpt.get();
        for (Annotation ann : attr.annotations()) {
            if (RULE_ANNOTATION_DESC.equals(ann.className().stringValue())) {
                for (AnnotationElement el : ann.elements()) {
                    if ("key".equals(el.name().stringValue()) && el.value() instanceof AnnotationValue.OfString sv) {
                        return sv.stringValue();
                    }
                }
            }
        }
        return null;
    }

    private static String resolveClassRepo(String defaultRepo, String entryName) {
        if (!"iac".equals(defaultRepo)) {
            return defaultRepo;
        }
        for (Map.Entry<String, String> entry : IAC_SUBREPO_MARKERS.entrySet()) {
            if (entryName.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    static boolean looksLikeIssueMessage(String s) {
        if (s == null) {
            return false;
        }
        String t = s.trim();
        if (t.length() < 12 || t.length() > 300) {
            return false;
        }
        if (t.contains("://") || t.contains("\n") || t.contains("<p>") || t.startsWith("SELECT ") || isDottedIdentifier(t)) {
            return false;
        }
        return HAS_SPACE_AND_WORDS.matcher(t).find();
    }

    private static boolean isDottedIdentifier(String s) {
        if (s.indexOf('.') <= 0 || s.indexOf(' ') >= 0) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isLetterOrDigit(c) && c != '_' && c != '.') {
                return false;
            }
        }
        return Character.isLowerCase(s.charAt(0));
    }

    private static boolean looksLikeStandaloneSentence(String s) {
        if (!looksLikeIssueMessage(s)) {
            return false;
        }
        String t = s.trim();
        char last = t.charAt(t.length() - 1);
        return Character.isUpperCase(t.charAt(0)) && (last == '.' || last == '!' || t.contains("`") || t.contains("%s"));
    }
}
