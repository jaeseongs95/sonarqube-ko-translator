# Sync and Translation Guide

[한국어](sync-and-translate.ko.md) · [Documentation Index](../guide.md)

This guide covers synchronizing new or modified source strings from a SonarQube Community Build instance, translating pending entries, importing them back into `sonar_l10n_ko`, and exporting clean public seeds. For CLI flags and environment variables, see the [CLI Reference](../reference/cli.md) and [Configuration Reference](../reference/configuration.md).

## Prerequisites

- Running SonarQube container (`SONAR_L10N_CONTAINER`) and HTTP API (`SONAR_L10N_API_URL`)
- Read-only JDBC credentials for the SonarQube database (`SONAR_L10N_SONAR_DB_*`)
- Write access to `sonar_l10n_ko` and working directory `SONAR_L10N_WORK_DIR`
- Docker CLI access on the host running `sync` (`SONAR_L10N_DOCKER_BIN`)

## Procedure

1. Load environment variables and run incremental synchronization. `sync --scope all` updates UI, settings (when `--settings-json` is passed), dashboards, rules, and instance issues; run `issue-templates` and `warnings` explicitly because they are excluded from `all`:

```bash
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar sync --scope all
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar sync --scope issue-templates
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar sync --scope warnings
```

2. Inspect synchronization counts and list pending work in PostgreSQL:

```bash
psql -h 127.0.0.1 -p 5433 -U sonar -d sonar_l10n_ko -c "
  SELECT 'ui' AS tbl, status, COUNT(*) FROM ui_l10n_ko GROUP BY status
  UNION ALL
  SELECT 'rules', status, COUNT(*) FROM rule_l10n_ko GROUP BY status
  UNION ALL
  SELECT 'issues', status, COUNT(*) FROM issue_msg_ko GROUP BY status
  UNION ALL
  SELECT 'templates', status, COUNT(*) FROM issue_msg_template_ko GROUP BY status
  ORDER BY 1, 2;"
```

3. For pending UI, settings, or dashboard rows, create a `{ "msg_key": "translated Korean text" }` JSON file and import it:

```bash
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar import-ui --in ui_translations.json
```

4. Extract unique untranslated rule title, HTML description, and `<pre><code>` comment segments, prepare a `{ "segment_id": "translated Korean text" }` JSON or JSONL map, and reconstruct the rules:

```bash
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar extract-rules --out /tmp/rule_dom_segments.jsonl.gz
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar reconstruct-rules --in /tmp/rule_dom_translated.json.gz
```

5. Extract pending exact issue messages (`issue:` prefix) and `$1..$N` templates (`tpl:` prefix), supply a `{ "id": "translated text or $1 template" }` map, and import them:

```bash
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar extract-issues --out /tmp/issue_msg_segments.jsonl.gz
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar import-issues --in /tmp/issue_msg_translated.json.gz
```

6. Export updated public seed archives (`issue_msg_ko` is excluded from `export-seed` so project-specific identifiers are never published) and refresh the running proxy cache:

```bash
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar export-seed --out-dir ./seed
curl -s -X POST http://127.0.0.1:9000/_l10n/reload
```

## Verification

Verify zero remaining `PENDING` or `NEEDS_UPDATE` items across all four translation tables and confirm the latest `l10n_sync_log` entries match your SonarQube version:

```bash
psql -h 127.0.0.1 -p 5433 -U sonar -d sonar_l10n_ko -c "
  SELECT sync_id, sonar_version, target_scope, inserted_cnt, updated_cnt, unchanged_cnt, deprecated_cnt
  FROM l10n_sync_log ORDER BY sync_id DESC LIMIT 10;"
```

## Troubleshooting

| Symptom | Cause | Resolution |
| --- | --- | --- |
| `docker cp` permission failure during `sync` | User lacks permission for `SONAR_L10N_DOCKER_BIN` or `SONAR_L10N_WORK_DIR` | Grant Docker access or run under the deployment account with read-write access to `SONAR_L10N_WORK_DIR` |
| `--scope=ui` ignored and runs `all` | `CliDispatcher` parses space-separated flags (`--scope ui`) only | Pass options with a space separator (`sync --scope ui`) |
| `extract-rules` skips an HTML rule change | `src_sha256` hash matches already `TRANSLATED` rows | Re-run `sync --scope rules` or verify the upstream rule text changed |
| Placeholder mismatch on imported `$1..$N` templates | Placeholder indices exceed capturing groups in `match_regex` | Keep original `$1..$N` placeholder indices intact when translating `tpl:` rows |
