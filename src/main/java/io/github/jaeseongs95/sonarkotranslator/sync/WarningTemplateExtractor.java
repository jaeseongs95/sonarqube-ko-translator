package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.transform.AnalysisWarningsPayloadTransformer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.classfile.instruction.ConstantInstruction.LoadConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Extracts SonarQube CE and scanner analysis warning message templates from server and analyzer JARs
 * using JDK 25 {@link ClassFile} bytecode inspection.
 */
@Component
public class WarningTemplateExtractor {

    private static final String WARNING_RULE_KEY = AnalysisWarningsPayloadTransformer.WARNING_RULE_KEY;
    private static final Set<String> WARN_METHODS = Set.of(
            "addUnique", "addWarning", "addWarningIfNotPresent", "add", "addAll"
    );
    private static final Set<String> WARN_OWNERS = Set.of(
            "org/sonar/api/notifications/AnalysisWarnings",
            "org/sonar/ce/task/log/CeTaskMessages"
    );
    private static final List<String> SQL_PREFIXES = List.of("SELECT ", "INSERT ", "UPDATE ", "DELETE ");
    private static final List<String> EXCLUDED_PREFIXES =
            loadResourceLines("/l10n/warning-excluded-prefixes.txt", false);
    private static final List<String> CURATED_COMPOSITE_TEMPLATES =
            loadResourceLines("/l10n/warning-curated-templates.txt", true);
    private static final Pattern HAS_TWO_WORDS = Pattern.compile("[A-Za-z]{2,}+\\s++[A-Za-z]{2,}+");

    private final IssueTemplateCompiler compiler;

    public WarningTemplateExtractor(IssueTemplateCompiler compiler) {
        this.compiler = compiler;
    }

    public List<IssueTemplateSpec> extractFromJar(Path jarPath) throws Exception {
        return extractFromJar(jarPath, BoundedJarReader.pluginScanBudget());
    }

    List<IssueTemplateSpec> extractFromJar(
            Path jarPath,
            BoundedJarReader.DecompressionBudget budget
    ) throws Exception {
        Map<String, IssueTemplateSpec> dedup = new LinkedHashMap<>();
        JarClassScanner.scanClassEntries(
                jarPath,
                name -> name.endsWith(".class"),
                (_name, classBytes) -> {
                    for (IssueTemplateSpec spec : extractFromClassBytes(classBytes)) {
                        dedup.putIfAbsent(spec.srcTemplate(), spec);
                    }
                },
                budget
        );
        return new ArrayList<>(dedup.values());
    }

    public List<IssueTemplateSpec> curatedCompositeTemplates() {
        List<IssueTemplateSpec> out = new ArrayList<>(CURATED_COMPOSITE_TEMPLATES.size());
        for (String raw : CURATED_COMPOSITE_TEMPLATES) {
            out.add(compiler.compileWarning(WARNING_RULE_KEY, raw));
        }
        return out;
    }

    List<IssueTemplateSpec> extractFromClassBytes(byte[] classBytes) {
        String rawIso = new String(classBytes, StandardCharsets.ISO_8859_1);
        if (!rawIso.contains("AnalysisWarnings") && !rawIso.contains("CeTaskMessages")) {
            return List.of();
        }
        ClassModel cm = ClassFile.of().parse(classBytes);
        List<String> candidates = new ArrayList<>();
        for (FieldModel fm : cm.fields()) {
            fm.findAttribute(Attributes.constantValue()).ifPresent(cv -> {
                if (cv.constant() instanceof StringEntry se) {
                    candidates.add(se.stringValue());
                }
            });
        }

        boolean callsWarn = false;
        for (MethodModel mm : cm.methods()) {
            var codeOpt = mm.findAttribute(Attributes.code());
            if (codeOpt.isPresent() && collectFromMethod(codeOpt.get(), candidates)) {
                callsWarn = true;
            }
        }
        if (!callsWarn) {
            return List.of();
        }

        Map<String, IssueTemplateSpec> dedup = new LinkedHashMap<>();
        for (String raw : candidates) {
            if (looksLikeWarningTemplate(raw)) {
                IssueTemplateSpec spec = compiler.compileWarning(WARNING_RULE_KEY, raw);
                dedup.putIfAbsent(spec.srcTemplate(), spec);
            }
        }
        return new ArrayList<>(dedup.values());
    }

    private static boolean collectFromMethod(CodeAttribute code, List<String> candidates) {
        boolean callsWarn = false;
        for (CodeElement el : code.elementList()) {
            if (el instanceof LoadConstantInstruction ldc && ldc.constantEntry() instanceof StringEntry se) {
                candidates.add(se.stringValue());
            } else if (el instanceof InvokeDynamicInstruction indy
                    && "makeConcatWithConstants".equals(indy.name().stringValue())) {
                addConcatRecipes(indy, candidates);
            } else if (el instanceof InvokeInstruction inv && isWarningInvocation(inv)) {
                callsWarn = true;
            }
        }
        return callsWarn;
    }

    private static void addConcatRecipes(InvokeDynamicInstruction indy, List<String> candidates) {
        for (var bsmArg : indy.bootstrapArgs()) {
            if (bsmArg instanceof String recipeRaw) {
                candidates.add(recipeRaw.replace("\u0001", "%s"));
            }
        }
    }

    private static boolean isWarningInvocation(InvokeInstruction inv) {
        String mname = inv.name().stringValue();
        if (!WARN_METHODS.contains(mname)) {
            return false;
        }
        String owner = inv.owner().asInternalName();
        return WARN_OWNERS.contains(owner) || owner.contains("AnalysisWarnings");
    }

    static boolean looksLikeWarningTemplate(String raw) {
        if (raw == null) {
            return false;
        }
        String t = raw.trim();
        if (t.length() < 20 || t.length() > 650 || t.contains("{}")) {
            return false;
        }
        if (startsWithAny(t, SQL_PREFIXES) || startsWithAny(t, EXCLUDED_PREFIXES)) {
            return false;
        }
        return HAS_TWO_WORDS.matcher(t).find();
    }

    private static List<String> loadResourceLines(String resourcePath, boolean unescapeNewlines) {
        try (InputStream is = WarningTemplateExtractor.class.getResourceAsStream(resourcePath)) {
            if (is == null) {
                throw new IllegalStateException("Missing resource: " + resourcePath);
            }
            List<String> lines = new ArrayList<>();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (!line.isEmpty()) {
                        lines.add(unescapeNewlines ? line.replace("\\n", "\n") : line);
                    }
                }
            }
            return List.copyOf(lines);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to load resource: " + resourcePath, e);
        }
    }

    private static boolean startsWithAny(String text, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (text.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
