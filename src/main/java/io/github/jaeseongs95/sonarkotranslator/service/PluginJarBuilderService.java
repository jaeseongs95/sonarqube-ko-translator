package io.github.jaeseongs95.sonarkotranslator.service;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Builds the extended SonarQube Korean Pack JAR using Java standard java.util.Properties and java.util.jar APIs.
 */
@Service
public class PluginJarBuilderService {

    private static final String CORE_KO_ENTRY = "org/sonar/l10n/core_ko.properties";
    private static final String EXT_EN_ENTRY = "org/sonar/l10n/l10nko.properties";
    private static final String EXT_KO_ENTRY = "org/sonar/l10n/l10nko_ko.properties";

    private final L10nAppProperties props;
    private final JdbcClient jdbc;

    public PluginJarBuilderService(L10nAppProperties props, JdbcClient jdbc) {
        this.props = props;
        this.jdbc = jdbc;
    }

    public void buildJar(String origJarOverride, String outJarOverride) throws Exception {
        Path origJar = Path.of(origJarOverride != null ? origJarOverride : props.getOrigJarPath());
        Path outJar = Path.of(outJarOverride != null ? outJarOverride : props.getTargetJarPath());
        Files.createDirectories(outJar.getParent());

        Map<String, String> coreUpdates = new LinkedHashMap<>();
        Map<String, String> extEn = new TreeMap<>();
        Map<String, String> extKo = new TreeMap<>();

        jdbc.sql("""
                SELECT msg_key, source_type, src_text, ko_text
                  FROM ui_l10n_ko
                 WHERE status = 'TRANSLATED'
                   AND ko_text IS NOT NULL
                   AND source_type IN ('UI_CORE', 'UI_FRONTEND', 'SETTING')
                """)
                .query((rs, _i) -> {
                    String k = rs.getString("msg_key");
                    String stype = rs.getString("source_type");
                    String src = rs.getString("src_text");
                    String ko = rs.getString("ko_text");
                    if ("UI_CORE".equals(stype)) {
                        coreUpdates.put(k, ko);
                    } else {
                        extEn.put(k, src);
                        extKo.put(k, ko);
                    }
                    return null;
                })
                .list();

        Properties coreProps = new Properties();
        try (JarFile jf = new JarFile(origJar.toFile())) {
            JarEntry ce = jf.getJarEntry(CORE_KO_ENTRY);
            if (ce != null) {
                try (InputStream is = jf.getInputStream(ce)) {
                    coreProps.load(is);
                }
            }

            // Apply UI_CORE updates + any SETTING keys that already exist in core_ko.properties
            int coreUpdated = 0;
            for (Map.Entry<String, String> e : coreUpdates.entrySet()) {
                coreProps.setProperty(e.getKey(), e.getValue());
                coreUpdated++;
            }
            for (String existingCoreKey : Set.copyOf(coreProps.stringPropertyNames())) {
                if (extKo.containsKey(existingCoreKey)) {
                    coreProps.setProperty(existingCoreKey, extKo.remove(existingCoreKey));
                    extEn.remove(existingCoreKey);
                    coreUpdated++;
                }
            }

            Properties extEnProps = new Properties();
            extEn.forEach(extEnProps::setProperty);
            Properties extKoProps = new Properties();
            extKo.forEach(extKoProps::setProperty);

            Path tmpOut = Files.createTempFile(outJar.getParent(), "l10n-ko-", ".jar.tmp");
            Set<String> overridden = Set.of(CORE_KO_ENTRY, EXT_EN_ENTRY, EXT_KO_ENTRY);
            try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(tmpOut))) {
                var entries = jf.entries();
                Set<String> written = new HashSet<>();
                while (entries.hasMoreElements()) {
                    JarEntry je = entries.nextElement();
                    if (overridden.contains(je.getName()) || !written.add(je.getName())) {
                        continue;
                    }
                    jos.putNextEntry(new JarEntry(je.getName()));
                    if (!je.isDirectory()) {
                        try (InputStream is = jf.getInputStream(je)) {
                            is.transferTo(jos);
                        }
                    }
                    jos.closeEntry();
                }

                writePropertiesEntry(jos, CORE_KO_ENTRY, coreProps, "SonarQube Korean Pack core_ko.properties");
                writePropertiesEntry(jos, EXT_EN_ENTRY, extEnProps, "SonarQube Korean Pack extended base keys");
                writePropertiesEntry(jos, EXT_KO_ENTRY, extKoProps, "SonarQube Korean Pack extended Korean translations");
            }

            Files.move(tmpOut, outJar, StandardCopyOption.REPLACE_EXISTING);
            try {
                Files.setPosixFilePermissions(outJar, PosixFilePermissions.fromString("rw-r-----"));
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystems (Windows) ignore POSIX permissions
            }
            System.out.printf("JAR_BUILT out=%s core_total=%d core_updated=%d ext_keys=%d%n",
                    outJar, coreProps.size(), coreUpdated, extKoProps.size());
        }
    }

    private void writePropertiesEntry(JarOutputStream jos, String name, Properties p, String comment) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        p.store(baos, comment);
        jos.putNextEntry(new JarEntry(name));
        jos.write(baos.toByteArray());
        jos.closeEntry();
    }
}
