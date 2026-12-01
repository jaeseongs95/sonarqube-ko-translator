# Configuration Reference

[한국어](configuration.ko.md) · [Documentation Index](../guide.md)

This document is the Single Source of Truth for environment variables and application properties defined in [`application.yml`](../../src/main/resources/application.yml), [`L10nAppProperties`](../../src/main/java/io/github/jaeseongs95/sonarkotranslator/config/L10nAppProperties.java), and [`.env.example`](../../.env.example).

## Environment Variables

| Environment Variable | Spring Property | Type | Required | Default | Scope | Description |
| --- | --- | --- | :---: | --- | --- | --- |
| `PROXY_HOST` | `server.address` | string | No | `127.0.0.1` | Runtime | Network bind address for the reverse proxy |
| `PROXY_PORT` | `server.port` | integer | No | `9000` | Runtime | TCP listen port for HTTP proxy and admin endpoints |
| `SONAR_L10N_UPSTREAM_URL` | `sonar.l10n.upstream-url` | string (URI) | No | `http://127.0.0.1:9001` | Runtime | Base URL of the upstream SonarQube server |
| `SPRING_DATASOURCE_URL` | `spring.datasource.url` | string (JDBC) | No | `jdbc:postgresql://127.0.0.1:5433/sonar_l10n_ko` | Runtime + CLI | JDBC URL of the localization PostgreSQL database |
| `SPRING_DATASOURCE_USERNAME` | `spring.datasource.username` | string | No | `sonar` | Runtime + CLI | Database username for `sonar_l10n_ko` |
| `SPRING_DATASOURCE_PASSWORD` | `spring.datasource.password` | string | Yes | *(empty)* | Runtime + CLI | Database password for `sonar_l10n_ko` |
| `SPRING_SQL_INIT_MODE` | `spring.sql.init.mode` | string | No | `always` | Runtime + CLI | Controls automatic execution of `classpath:schema.sql` (`always` or `never`) |
| `SONAR_L10N_RELOAD_INTERVAL_MS` | `sonar.l10n.reload-interval-ms` | long (ms) | No | `60000` | Runtime | Delay between scheduled `MAX(modi_dttm)` cache checks |
| `SONAR_L10N_MAX_TRANSFORM_BYTES` | `sonar.l10n.max-transform-bytes` | long (bytes) | No | `33554432` | Runtime | Maximum upstream JSON body size buffered for transformation (larger payloads pass through untouched) |
| `SONAR_L10N_API_URL` | `sonar.l10n.api-url` | string (URI) | No | `http://127.0.0.1:9001` | CLI `sync` | Base URL used by `sync` to fetch SonarQube version and API metadata |
| `SONAR_L10N_SONAR_DB_URL` | `sonar.l10n.sonar-db-url` | string (JDBC) | No | `jdbc:postgresql://127.0.0.1:5433/sonarqube` | CLI `sync` | Read-only JDBC URL of the SonarQube core database |
| `SONAR_L10N_SONAR_DB_USERNAME` | `sonar.l10n.sonar-db-username` | string | No | `${SPRING_DATASOURCE_USERNAME}` (`sonar`) | CLI `sync` | Read-only username for the SonarQube database |
| `SONAR_L10N_SONAR_DB_PASSWORD` | `sonar.l10n.sonar-db-password` | string | No | `${SPRING_DATASOURCE_PASSWORD}` | CLI `sync` | Read-only password for the SonarQube database |
| `SONAR_L10N_CONTAINER` | `sonar.l10n.sonar-container` | string | No | `sonarqube` | CLI `sync` | Docker container name (`^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$`) inspected for web JS bundles and analyzer JARs |
| `SONAR_L10N_WORK_DIR` | `sonar.l10n.work-dir` | string (path) | No | `/opt/sonarqube-l10n/work` | CLI `sync` | Temporary staging directory for container file copies |
| `SONAR_L10N_DOCKER_BIN` | `sonar.l10n.docker-bin` | string (path) | No | `/usr/bin/docker` | CLI `sync` | Absolute path to the Docker CLI executable (relative paths and bare names are rejected) |

## Fixed Application Defaults

These properties are configured in [`application.yml`](../../src/main/resources/application.yml) and can be overridden using standard Spring Boot `--property=value` flags or `SPRING_*` environment variables if needed:

| Property | Value | Purpose |
| --- | --- | --- |
| `spring.application.name` | `sonarqube-ko-translator` | Spring application identifier |
| `server.forward-headers-strategy` | `framework` | Enables framework-level forwarded header handling for reverse proxies |
| `spring.threads.virtual.enabled` | `true` | Enables Java 25 virtual threads for gateway and MVC handling |
| `spring.datasource.driver-class-name` | `org.postgresql.Driver` | PostgreSQL JDBC driver for runtime deployments |
| `spring.sql.init.schema-locations` | `classpath:schema.sql` | Portable ANSI SQL DDL applied when `SPRING_SQL_INIT_MODE=always` |
| `spring.servlet.multipart.max-file-size` | `256MB` | Matches large scanner report uploads forwarded to `/api/ce/submit` |
| `spring.servlet.multipart.max-request-size` | `256MB` | Total multipart request limit for proxied report submissions |
| `spring.task.scheduling.pool.size` | `2` | Thread pool size for background cache refresh scheduling |
| `management.endpoints.web.exposure.include` | `health,info` | Exposes only `/actuator/health` and `/actuator/info` |
| `management.endpoint.health.show-details` | `never` | Prevents internal health check details from appearing in responses |
