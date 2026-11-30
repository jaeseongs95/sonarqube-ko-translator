# Migration Guide (v1.x to v2.0)

[한국어](migration.ko.md) · [Documentation Index](../guide.md)

This guide covers upgrading an existing `v1.x` deployment—which depended on `sonar-l10n-ko-plugin-*.jar` inside SonarQube—to the `v2.0+` plugin-free reverse proxy architecture. For configuration defaults and CLI options, see the [Configuration Reference](../reference/configuration.md) and [CLI Reference](../reference/cli.md).

## Prerequisites

- Running `v1.x` deployment with access to `/opt/sonarqube-l10n/.env` and PostgreSQL `sonar_l10n_ko`
- Permission to remove plugin JARs inside the SonarQube container and restart SonarQube
- Release assets (`sonarqube-ko-translator-*.jar` and seed `.jsonl.gz` files) downloaded and checksum-verified

## Procedure

1. Back up the existing localization database and `.env` file before making changes:

```bash
cp /opt/sonarqube-l10n/.env /opt/sonarqube-l10n/.env.bak
pg_dump -h 127.0.0.1 -p 5433 -U sonar -Fc sonar_l10n_ko > sonar_l10n_ko_pre_v2.dump
```

2. Remove any Korean language plugin JAR from SonarQube's `extensions/plugins/` directory and restart the SonarQube container:

```bash
docker exec -u 0 sonarqube rm -f /opt/sonarqube/extensions/plugins/sonar-l10n-ko-plugin-*.jar
docker restart sonarqube
```

3. Remove the obsolete v1.x environment variables (`SONAR_L10N_ORIG_JAR` and `SONAR_L10N_TARGET_JAR`) from `/opt/sonarqube-l10n/.env`, and remove any scripts invoking the removed `build-jar` subcommand.

4. Deploy the v2.x JAR and import the updated seed archives to populate `UI_CORE` entries in `ui_l10n_ko`:

```bash
cp sonarqube-ko-translator-*.jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar import-seed --seed-dir /opt/sonarqube-l10n/seed
```

5. Restart the reverse proxy service and trigger a cache check:

```bash
sudo systemctl restart sonarqube-l10n-proxy.service
curl -s -X POST http://127.0.0.1:9000/_l10n/reload
```

## Verification

1. Confirm SonarQube's plugin directory no longer holds a Korean plugin JAR:

```bash
docker exec sonarqube ls -la /opt/sonarqube/extensions/plugins/
```

2. Confirm proxy localization, cache-buster (`ts`) handling, and `?locale=en` isolation:

```bash
curl -s "http://127.0.0.1:9000/api/l10n/index?locale=ko&ts=1" | head -c 120
curl -s -H "Accept-Language: ko-KR" "http://127.0.0.1:9000/api/l10n/index?locale=en" | head -c 120
```

Expected behavior: `?locale=ko&ts=1` returns HTTP `200` with `"effectiveLocale":"ko"`, while `?locale=en` returns `"effectiveLocale":"en"`. Also confirm `uiMessages` in the `/_l10n/reload` response is greater than `9000`.

## Troubleshooting

| Symptom | Cause | Resolution |
| --- | --- | --- |
| SonarQube container fails health checks after plugin removal | SonarQube still booting (`26.11.0` takes ~60s) | Wait for `GET http://127.0.0.1:9001/api/system/status` to report `"status":"UP"` |
| Browser receives old v1 UI strings or `Unknown command: build-jar` | Existing v1 scripts or browser caches remain active | Remove `build-jar` calls from cron/systemd scripts and perform a hard browser reload |
| `/api/l10n/index?locale=ko` returns `"effectiveLocale":"en"` | `ui_l10n_ko` seeds were not imported into PostgreSQL | Re-run `import-seed --seed-dir /opt/sonarqube-l10n/seed` and call `POST /_l10n/reload` |
