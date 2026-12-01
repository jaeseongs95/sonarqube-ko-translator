package io.github.jaeseongs95.sonarkotranslator.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

class L10nAppPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(TestPropsConfig.class);

    @Test
    void bindsDefaultConfigurationPropertiesThroughSpringBoot() {
        runner.run(ctx -> {
            L10nAppProperties p = ctx.getBean(L10nAppProperties.class);
            assertThat(p.getUpstreamUrl()).isEqualTo("http://127.0.0.1:9001");
            assertThat(p.getApiUrl()).isEqualTo("http://127.0.0.1:9001");
            assertThat(p.getReloadIntervalMs()).isEqualTo(60_000L);
            assertThat(p.getSonarContainer()).isEqualTo("sonarqube");
            assertThat(p.getSonarDbUrl()).isEqualTo("jdbc:postgresql://127.0.0.1:5433/sonarqube");
            assertThat(p.getSonarDbUsername()).isEqualTo("sonar");
            assertThat(p.getSonarDbPassword()).isEmpty();
            assertThat(p.getWorkDir()).isEqualTo("/opt/sonarqube-l10n/work");
            assertThat(p.getDockerBin()).isEqualTo("/usr/bin/docker");
            assertThat(p.getMaxTransformBytes()).isEqualTo(33_554_432L);
        });
    }

    @Test
    void bindsCustomOverridesIncludingMaxTransformBytes() {
        runner.withPropertyValues(
                        "sonar.l10n.upstream-url=http://localhost:9002",
                        "sonar.l10n.api-url=http://localhost:9003",
                        "sonar.l10n.reload-interval-ms=15000",
                        "sonar.l10n.sonar-container=sq-custom",
                        "sonar.l10n.sonar-db-url=jdbc:postgresql://localhost:5433/sonarqube",
                        "sonar.l10n.sonar-db-username=sonaruser",
                        "sonar.l10n.sonar-db-password=secret-val",
                        "sonar.l10n.work-dir=/tmp/sq-work",
                        "sonar.l10n.docker-bin=/usr/local/bin/docker",
                        "sonar.l10n.max-transform-bytes=1048576"
                )
                .run(ctx -> {
                    L10nAppProperties p = ctx.getBean(L10nAppProperties.class);
                    assertThat(p.getUpstreamUrl()).isEqualTo("http://localhost:9002");
                    assertThat(p.getApiUrl()).isEqualTo("http://localhost:9003");
                    assertThat(p.getReloadIntervalMs()).isEqualTo(15_000L);
                    assertThat(p.getSonarContainer()).isEqualTo("sq-custom");
                    assertThat(p.getSonarDbUrl()).isEqualTo("jdbc:postgresql://localhost:5433/sonarqube");
                    assertThat(p.getSonarDbUsername()).isEqualTo("sonaruser");
                    assertThat(p.getSonarDbPassword()).isEqualTo("secret-val");
                    assertThat(p.getWorkDir()).isEqualTo("/tmp/sq-work");
                    assertThat(p.getDockerBin()).isEqualTo("/usr/local/bin/docker");
                    assertThat(p.getMaxTransformBytes()).isEqualTo(1_048_576L);
                });
    }

    @Test
    void detectsJsonAndProblemJsonContentTypesStrictly() {
        assertThat(GatewayRoutesConfig.isJsonContentType(org.springframework.http.MediaType.APPLICATION_JSON)).isTrue();
        assertThat(GatewayRoutesConfig.isJsonContentType(org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON)).isTrue();
        assertThat(GatewayRoutesConfig.isJsonContentType(null)).isFalse();
        assertThat(GatewayRoutesConfig.isJsonContentType(org.springframework.http.MediaType.TEXT_PLAIN)).isFalse();
        assertThat(GatewayRoutesConfig.isJsonContentType(org.springframework.http.MediaType.TEXT_HTML)).isFalse();
    }

    @Configuration
    @EnableConfigurationProperties(L10nAppProperties.class)
    static class TestPropsConfig {
    }
}
