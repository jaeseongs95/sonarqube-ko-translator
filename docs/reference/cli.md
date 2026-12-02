# CLI Reference

[한국어](cli.ko.md) · [Documentation Index](../guide.md)

This document specifies the CLI invocation syntax, subcommands, `sync` scopes, file formats, and stdout contracts implemented in `SonarKoTranslatorApplication`, `CliDispatcher`, and `CliCommandsConfig`.

## Invocation Contract

```text
java [jvm-options] -jar sonarqube-ko-translator.jar [command] [--flag value ...]
```

- When invoked with **no arguments** or when the first argument begins with `-` (for example `--server.port=9000`), the application starts as an HTTP reverse proxy server.
- When invoked with a non-flag first argument, the application starts with `WebApplicationType.NONE`, runs the matching `CliCommand`, and exits.
- `CliDispatcher.parseFlags` parses **space-separated pairs** (`--flag value`). Equals-delimited flags such as `--scope=ui` are ignored.
- Passing an unregistered command throws `IllegalArgumentException("Unknown command: <name>")`. Missing a required option throws `IllegalArgumentException("Missing required option: --<key>")`.

## Commands

| Command | Required Flags | Optional Flags (Default) | Behavior |
| --- | --- | --- | --- |
| *(none)* | — | Standard Spring Boot `--*` flags | Starts the offline Spring Cloud Gateway WebMVC reverse proxy |
| `sync` | — | `--scope` (`all`), `--settings-json` (`null`) | Synchronizes source entries from SonarQube into `sonar_l10n_ko` and logs counts to `l10n_sync_log` |
| `import-ui` | `--in <path>` | — | Updates `ui_l10n_ko` rows (`status='TRANSLATED'`) from a JSON map |
| `extract-rules` | — | `--out` (`/tmp/rule_dom_segments.jsonl.gz`) | Extracts unique `PENDING`/`NEEDS_UPDATE` rule segments ordered by primary languages |
| `reconstruct-rules` | `--in <path>` | — | Reassembles rule titles and HTML/code descriptions into `rule_l10n_ko` (`status='TRANSLATED'`) |
| `extract-issues` | — | `--out` (`/tmp/issue_msg_segments.jsonl.gz`) | Extracts pending `issue_msg_ko` and `issue_msg_template_ko` rows into gzip JSONL |
| `import-issues` | `--in <path>` | — | Batch-updates `issue_msg_ko` (`issue:` prefix) and `issue_msg_template_ko` (`tpl:` prefix) |
| `export-seed` | — | `--out-dir` (`/opt/sonarqube-l10n/seed`) | Exports `TRANSLATED` UI, rule, and linear-safe template tables to portable `.jsonl.gz` archives |
| `import-seed` | — | `--seed-dir` (`/opt/sonarqube-l10n/seed`) | Upserts `.jsonl.gz` seed files via ANSI SQL `MERGE INTO` inside a single transaction, skips non-linear issue templates, and prunes legacy unsafe rows from `issue_msg_template_ko` |

## `sync` Scopes

Running `sync --scope all` executes all `SyncTask` beans whose `includedInAll()` returns `true` in ascending `order()` sequence.

| Scope | Order | Included in `all` | Source | Target Table |
| --- | :---: | :---: | --- | --- |
| `ui` | `10` | Yes | SonarQube container `web/js/messages-*.js`, `sonar-application-*.jar` (`core.properties`, `authbitbucket.properties`), and `/api/l10n/index?locale=ko` | `ui_l10n_ko` (`UI_FRONTEND`, `UI_CORE`) |
| `settings` | `20` | Yes | Optional `--settings-json <path>` and SonarQube settings/plugin definitions | `ui_l10n_ko` (`SETTING`) |
| `dashboards` | `30` | Yes | SonarQube container `sonar-application-*.jar` built-in dashboard definitions | `ui_l10n_ko` (`DASHBOARD`) |
| `rules` | `40` | Yes | Read-only SonarQube DB active rules (`__name__` and HTML sections) | `rule_l10n_ko` |
| `issues` | `50` | Yes | Read-only SonarQube DB distinct open/active issue and hotspot messages | `issue_msg_ko` |
| `issue-templates` | `60` | No | Bytecode inspection (`java.lang.classfile`) of `/opt/sonarqube/lib/extensions/sonar-*-plugin-*.jar` | `issue_msg_template_ko` |
| `warnings` | `70` | No | Curated composite templates + SonarQube core/plugin bytecode warning messages | `issue_msg_template_ko` (`rule_key='__analysis_warning__'`) |

## Input and Output File Formats

| Command | Format | Schema |
| --- | --- | --- |
| `import-ui --in` | JSON (`JsonFileSupport.readJsonAny`) | Object mapping `msg_key` -> Korean string (`{ "key": "ko" }`); blank values are skipped |
| `extract-rules --out` | Gzip JSONL | One JSON object per line: `{ "id": "<seg_id>", "k": "title\|body\|comment", "t": "<source>" }` |
| `reconstruct-rules --in` | JSON or Gzip JSON | Object mapping `segment_id` -> Korean string (`{ "seg_id": "ko" }`) |
| `extract-issues --out` | Gzip JSONL | Exact row: `{ "id": "issue:<rule_key>\|<src_sha256>", "k": "issue", "r": "<rule_key>", "t": "<src_text>" }`<br>Template row: `{ "id": "tpl:<rule_key>\|<template_sha256>", "k": "template", "r": "<rule_key>", "t": "<src_template>" }` |
| `import-issues --in` | JSON or Gzip JSON | Object mapping `issue:<rule_key>\|<src_sha256>` or `tpl:<rule_key>\|<template_sha256>` -> Korean string |
| `export-seed` / `import-seed` | Gzip JSONL | `ui_l10n_ko.jsonl.gz`, `rule_l10n_ko.jsonl.gz`, `issue_msg_template_ko.jsonl.gz` (does not export `issue_msg_ko`) |

## Stdout Summaries and Exit Codes

- **Exit code `0`**: Command completed cleanly and committed any open transaction.
- **Non-zero exit code**: Thrown on invalid command/option (`IllegalArgumentException`), database error, or file/container I/O error.

Representative stdout summaries:

```text
SonarQube version: 26.11.0.134175
[SYNC RULES] inserted=0 updated=0 unchanged=30840 deprecated=0
IMPORTED_UI count=320
EXTRACTED_SEGMENTS total=120 title=10 body=95 comment=15 uniqueHashes=40 fileSize=8192
RECONSTRUCTED hashes=40 status=[TRANSLATED=30840]
EXTRACTED_ISSUES total=15 exact=5 templates=10 fileSize=2048
IMPORTED_ISSUES exact=5 templates=10
EXPORTED ui=9392 (816352B) rules=30840 (7695432B) issueTemplates=2935 (333475B)
IMPORTED_SEED ui=9392 rules=30840 issueTemplates=2935
```
