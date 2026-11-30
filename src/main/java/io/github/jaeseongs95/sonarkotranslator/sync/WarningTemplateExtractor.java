package io.github.jaeseongs95.sonarkotranslator.sync;

import io.github.jaeseongs95.sonarkotranslator.transform.AnalysisWarningsPayloadTransformer;
import java.io.InputStream;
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
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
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
    private static final List<String> EXCLUDED_PREFIXES = List.of(
            "Troubleshooting guide: http",
            "You can get help on the community forum",
            "Read more about how",
            "SCM Publisher ",
            "Propagate analysis warnings",
            "Check upgrade possibility",
            "Automatically transitioned from SonarLint",
            "file can't be null",
            "warnings already commit",
            "No unit test results property",
            "Unable to close report",
            "Missing blame information for the following files:",
            "This may lead to missing/broken features in SonarQube",
            "Invalid value of",
            "Property '",
            "Importing ",
            "Reading report",
            "Coverage report doesn't exist",
            "Using pattern "
    );
    private static final List<String> CURATED_COMPOSITE_TEMPLATES = List.of(
            "Missing '%s' and '%s' properties. You might end up with less precise analysis results.",
            "Missing '%s' property. You might end up with less precise analysis results.",
            "Missing blame information for %d %s. This may lead to some features not working correctly. Please check the analysis logs and refer to <a href=\"%s\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>.",
            "Could not find ref '%s' in refs/heads, refs/remotes, refs/remotes/upstream or refs/remotes/origin. You may see unexpected issues and changes. Please make sure to fetch this ref before pull request analysis and refer to <a href=\"%s\" rel=\"noopener noreferrer\" target=\"_blank\">the documentation</a>",
            "Could not find ref '%s' in refs/heads, refs/remotes, refs/remotes/upstream or refs/remotes/origin. You may see unexpected issues and changes. Please make sure to fetch this ref before pull request analysis",
            "The token used for this analysis will expire on: %s\nAfter this date, the token can no longer be used to execute the analysis. Please consider generating a new token and updating it in the locations where it is in use.",
            "Your code is analyzed as compatible with Python versions %s through %s by default. You can get a more precise analysis by setting the Python version or version range in your configuration via the parameter \"sonar.python.version\"",
            "Inconsistent %s data detected on file '%s'. File source may have been modified while analysis was running.",
            "Inconsistent %s data detected on some files (%s in total). File source may have been modified while analysis was running.%s",
            "No report was found for %s using pattern %s",
            "Some JaCoCo coverage reports could not be matched to any analysed source file. No coverage was imported from them; see the analysis logs for details.",
            "Shallow clone detected during the analysis. Some files will miss SCM information. This will affect features like auto-assignment of issues. Please configure your build to disable shallow clone.",
            "SonarPython detected files that look like test code but 'sonar.tests' is not configured. Rules targeting production code were not executed on these files. Configure 'sonar.tests' in your project properties for a more accurate analysis.",
            "There are problems with file encoding in the source code. Please check the scanner logs for more details."
    );
    private static final Pattern HAS_TWO_WORDS = Pattern.compile("[A-Za-z]{2,}+\\s++[A-Za-z]{2,}+");

    private final IssueTemplateCompiler compiler;

    public WarningTemplateExtractor(IssueTemplateCompiler compiler) {
        this.compiler = compiler;
    }

    public List<IssueTemplateSpec> extractFromJar(Path jarPath) throws Exception {
        Map<String, IssueTemplateSpec> dedup = new LinkedHashMap<>();
        try (JarFile jf = new JarFile(jarPath.toFile())) {
            Enumeration<JarEntry> entries = jf.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class")) {
                    continue;
                }
                byte[] classBytes;
                try (InputStream is = jf.getInputStream(entry)) {
                    classBytes = is.readAllBytes();
                }
                for (IssueTemplateSpec spec : extractFromClassBytes(classBytes)) {
                    dedup.putIfAbsent(spec.srcTemplate(), spec);
                }
            }
        }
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

    private static boolean startsWithAny(String text, List<String> prefixes) {
        for (String prefix : prefixes) {
            if (text.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
