package io.github.jaeseongs95.sonarkotranslator.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "sonar.l10n")
public class L10nAppProperties {

    private String upstreamUrl = "http://127.0.0.1:9001";
    private String apiUrl = "http://127.0.0.1:9001";
    private long reloadIntervalMs = 60_000L;
    private String sonarContainer = "sonarqube";
    private String origJarPath = "/opt/sonarqube/backup/sonar-l10n-ko-plugin-25.8.jar.orig";
    private String targetJarPath = "/var/lib/docker/volumes/sonarqube_sonarqube_extensions/_data/plugins/sonar-l10n-ko-plugin-25.8.jar";
    private String sonarDbUrl = "jdbc:postgresql://127.0.0.1:5433/sonarqube";
    private String sonarDbUsername = "sonar";
    private String sonarDbPassword = "";
    private String workDir = "/opt/sonarqube-l10n/work";
    private String dockerBin = "/usr/bin/docker";

    public String getUpstreamUrl() {
        return upstreamUrl;
    }

    public void setUpstreamUrl(String upstreamUrl) {
        this.upstreamUrl = upstreamUrl;
    }

    public String getApiUrl() {
        return apiUrl;
    }

    public void setApiUrl(String apiUrl) {
        this.apiUrl = apiUrl;
    }

    public long getReloadIntervalMs() {
        return reloadIntervalMs;
    }

    public void setReloadIntervalMs(long reloadIntervalMs) {
        this.reloadIntervalMs = reloadIntervalMs;
    }

    public String getSonarContainer() {
        return sonarContainer;
    }

    public void setSonarContainer(String sonarContainer) {
        this.sonarContainer = sonarContainer;
    }

    public String getOrigJarPath() {
        return origJarPath;
    }

    public void setOrigJarPath(String origJarPath) {
        this.origJarPath = origJarPath;
    }

    public String getTargetJarPath() {
        return targetJarPath;
    }

    public void setTargetJarPath(String targetJarPath) {
        this.targetJarPath = targetJarPath;
    }

    public String getSonarDbUrl() {
        return sonarDbUrl;
    }

    public void setSonarDbUrl(String sonarDbUrl) {
        this.sonarDbUrl = sonarDbUrl;
    }

    public String getSonarDbUsername() {
        return sonarDbUsername;
    }

    public void setSonarDbUsername(String sonarDbUsername) {
        this.sonarDbUsername = sonarDbUsername;
    }

    public String getSonarDbPassword() {
        return sonarDbPassword;
    }

    public void setSonarDbPassword(String sonarDbPassword) {
        this.sonarDbPassword = sonarDbPassword;
    }

    public String getWorkDir() {
        return workDir;
    }

    public void setWorkDir(String workDir) {
        this.workDir = workDir;
    }

    public String getDockerBin() {
        return dockerBin;
    }

    public void setDockerBin(String dockerBin) {
        this.dockerBin = dockerBin;
    }
}
