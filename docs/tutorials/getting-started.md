# Getting Started

[한국어](getting-started.ko.md) · [Documentation Index](../guide.md)

In this tutorial, you download the latest release, initialize the `sonar_l10n_ko` database with pre-translated seeds, start the reverse proxy, and verify localized responses against a running SonarQube instance.

## Prerequisites

- Linux, macOS, or Windows host with Java 25 (Eclipse Temurin 25 LTS recommended)
- PostgreSQL 15 or newer with permission to create databases
- SonarQube Community Build `26.11.0` listening on `http://127.0.0.1:9001` with no Korean localization plugin JAR installed
- GitHub CLI (`gh`) and `curl`

## Step 1: Create the workspace and download release files

Create `/opt/sonarqube-l10n`, download the latest release assets, and verify the SHA-256 checksums:

```bash
sudo mkdir -p /opt/sonarqube-l10n/seed
cd /opt/sonarqube-l10n
gh release download --repo jaeseongs95/sonarqube-ko-translator --dir . --clobber
sha256sum -c SHA256SUMS.txt
cp sonarqube-ko-translator-*.jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar
mv *.jsonl.gz /opt/sonarqube-l10n/seed/
```

Expected output from `sha256sum`: each file reports `OK`.

## Step 2: Create the database and environment file

Create the `sonar_l10n_ko` database in PostgreSQL, then create `/opt/sonarqube-l10n/.env`:

```bash
psql -U postgres -c "CREATE DATABASE sonar_l10n_ko;"
cat <<'EOF' > /opt/sonarqube-l10n/.env
SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5433/sonar_l10n_ko
SPRING_DATASOURCE_USERNAME=sonar
SPRING_DATASOURCE_PASSWORD=CHANGE_ME
PROXY_HOST=127.0.0.1
PROXY_PORT=9000
SONAR_L10N_UPSTREAM_URL=http://127.0.0.1:9001
EOF
chmod 600 /opt/sonarqube-l10n/.env
```

Replace `CHANGE_ME` and port `5433` with your PostgreSQL credentials and port.

## Step 3: Load pre-translated seeds

Load environment variables and import the gzip JSONL seed files. Spring Boot runs `schema.sql` automatically on startup:

```bash
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar import-seed --seed-dir /opt/sonarqube-l10n/seed
```

Expected output:

```text
IMPORTED_SEED ui=9392 rules=30840 issueTemplates=2935
```

## Step 4: Start the reverse proxy

Start the application without CLI subcommands:

```bash
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx256m -Xms128m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar
```

Expected startup log includes:

```text
Loaded l10n cache: ruleNames=11895, ruleSections=18945, dashboards=17, uiMessages=9375, issueMessages=0, issueTemplateRules=1835
```

## Step 5: Verify health and localization

In a second terminal, test health and both localized and English bundle responses:

```bash
curl -s http://127.0.0.1:9000/actuator/health
curl -s "http://127.0.0.1:9000/api/l10n/index?locale=ko" | head -c 120
curl -s -H "Accept-Language: ko-KR" "http://127.0.0.1:9000/api/l10n/index?locale=en" | head -c 120
```

Expected results:

- `/actuator/health` returns `{"status":"UP"}`.
- `?locale=ko` returns `"effectiveLocale":"ko"` with Korean message overlays.
- `?locale=en` returns `"effectiveLocale":"en"` unchanged even when `Accept-Language: ko-KR` is sent.

## Next steps

- Configure `systemd` and Nginx TLS using the [Operations Guide](../guides/operations.md).
- Inspect all environment variables in the [Configuration Reference](../reference/configuration.md).
- Read [Architecture and Trust Boundaries](../architecture/overview.md) to understand how requests flow through the proxy.
