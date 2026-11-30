package io.github.jaeseongs95.sonarkotranslator.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class L10nAppPropertiesTest {

    @Test
    void supportsAllConfigurationPropertiesGettersAndSetters() {
        L10nAppProperties p = new L10nAppProperties();
        assertEquals("http://127.0.0.1:9001", p.getUpstreamUrl());
        assertEquals("http://127.0.0.1:9001", p.getApiUrl());
        assertEquals(60_000L, p.getReloadIntervalMs());
        assertEquals("sonarqube", p.getSonarContainer());
        assertEquals("/opt/sonarqube-l10n/work", p.getWorkDir());
        assertEquals("/usr/bin/docker", p.getDockerBin());

        p.setUpstreamUrl("http://localhost:9002");
        p.setApiUrl("http://localhost:9003");
        p.setReloadIntervalMs(15_000L);
        p.setSonarContainer("sq-custom");
        p.setOrigJarPath("/tmp/orig.jar");
        p.setTargetJarPath("/tmp/target.jar");
        p.setSonarDbUrl("jdbc:postgresql://localhost:5433/sonarqube");
        p.setSonarDbUsername("sonaruser");
        p.setSonarDbPassword("pw");
        p.setWorkDir("/tmp/sq-work");
        p.setDockerBin("/usr/local/bin/docker");

        assertEquals("http://localhost:9002", p.getUpstreamUrl());
        assertEquals("http://localhost:9003", p.getApiUrl());
        assertEquals(15_000L, p.getReloadIntervalMs());
        assertEquals("sq-custom", p.getSonarContainer());
        assertEquals("/tmp/orig.jar", p.getOrigJarPath());
        assertEquals("/tmp/target.jar", p.getTargetJarPath());
        assertEquals("jdbc:postgresql://localhost:5433/sonarqube", p.getSonarDbUrl());
        assertEquals("sonaruser", p.getSonarDbUsername());
        assertEquals("pw", p.getSonarDbPassword());
        assertEquals("/tmp/sq-work", p.getWorkDir());
        assertEquals("/usr/local/bin/docker", p.getDockerBin());
    }
}
