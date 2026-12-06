# CLI 레퍼런스

[문서 목차](../guide.md)

이 문서는 `SonarKoTranslatorApplication`, `CliDispatcher`, `CliCommandsConfig`에 구현된 CLI 호출 규약, 서브커맨드, `sync` 스코프, 입출력 파일 형식, 표준 출력 요약을 명세합니다.

## 호출 규약

```text
java [jvm-options] -jar sonarqube-ko-translator.jar [command] [--flag value ...]
```

- **인자가 없거나** 첫 번째 인자가 `-`로 시작하면(예: `--server.port=9000`) HTTP 리버스 프록시 서버 모드로 기동합니다.
- 첫 번째 인자가 `-`로 시작하지 않으면 `WebApplicationType.NONE`으로 해당 `CliCommand`를 실행한 뒤 종료합니다.
- `CliDispatcher.parseFlags`는 **공백으로 구분된 쌍**(`--flag value`)만 파싱합니다. `--scope=ui` 같은 등호 구문은 무시됩니다.
- 미등록 커맨드는 `IllegalArgumentException("Unknown command: <name>")`, 필수 옵션 누락은 `IllegalArgumentException("Missing required option: --<key>")`를 발생시킵니다.

## 서브커맨드 목록

| 커맨드 | 필수 플래그 | 선택 플래그 (기본값) | 동작 |
| --- | --- | --- | --- |
| *(인자 없음)* | — | 표준 Spring Boot `--*` 옵션 | 오프라인 Spring Cloud Gateway WebMVC 리버스 프록시 서버 기동 |
| `sync` | — | `--scope` (`all`), `--settings-json` (`null`) | SonarQube 원문을 `sonar_l10n_ko`에 증분 동기화하고 `l10n_sync_log` 기록 |
| `import-ui` | `--in <path>` | — | JSON 매핑으로 `ui_l10n_ko` 행을 `TRANSLATED` 상태로 갱신 |
| `extract-rules` | — | `--out` (`/tmp/rule_dom_segments.jsonl.gz`) | `PENDING`/`NEEDS_UPDATE` 규칙에서 고유 세그먼트 추출 |
| `reconstruct-rules` | `--in <path>` | — | 번역된 세그먼트를 규칙 제목 및 HTML/코드 설명으로 재조립해 `rule_l10n_ko`에 반영 |
| `extract-issues` | — | `--out` (`/tmp/issue_msg_segments.jsonl.gz`) | 미번역 `issue_msg_ko` 및 `issue_msg_template_ko` 항목을 gzip JSONL로 추출 |
| `import-issues` | `--in <path>` | — | `issue_msg_ko`(`issue:` 접두사)와 `issue_msg_template_ko`(`tpl:` 접두사) 일괄 갱신 |
| `export-seed` | — | `--out-dir` (`/opt/sonarqube-l10n/seed`) | `TRANSLATED` UI·규칙 및 선형 안전 템플릿 데이터를 `.jsonl.gz` 아카이브로 내보내기 |
| `import-seed` | — | `--seed-dir` (`/opt/sonarqube-l10n/seed`) | 단일 트랜잭션 내에서 ANSI SQL `MERGE INTO`로 `.jsonl.gz` 시드를 일괄 적재하며, 비선형 이슈 템플릿을 건너뛰고 `issue_msg_template_ko`의 구버전 비안전 잔존 행을 자동 정리 |

## `sync` 스코프 매트릭스

`sync --scope all`은 `includedInAll()`이 `true`인 `SyncTask` 빈을 `order()` 오름차순으로 실행합니다.

| 스코프 | 순서 | `all` 포함 | 원천 데이터 | 대상 테이블 |
| --- | :---: | :---: | --- | --- |
| `ui` | `10` | 예 | SonarQube 컨테이너 `web/js/messages-*.js`, `sonar-application-*.jar`(`core.properties`, `authbitbucket.properties`), `/api/l10n/index?locale=ko` | `ui_l10n_ko` (`UI_FRONTEND`, `UI_CORE`) |
| `settings` | `20` | 예 | 선택적 `--settings-json <path>` 및 SonarQube 설정/플러그인 정의 | `ui_l10n_ko` (`SETTING`) |
| `dashboards` | `30` | 예 | SonarQube 컨테이너 `sonar-application-*.jar` 내장 대시보드 정의 | `ui_l10n_ko` (`DASHBOARD`) |
| `rules` | `40` | 예 | 읽기 전용 SonarQube DB 활성 코딩 규칙(`__name__` 및 HTML 섹션) | `rule_l10n_ko` |
| `issues` | `50` | 예 | 읽기 전용 SonarQube DB 고유 이슈·핫스팟 원문 메시지 | `issue_msg_ko` |
| `issue-templates` | `60` | 아니오 | `/opt/sonarqube/lib/extensions/sonar-*-plugin-*.jar` 바이트코드(`java.lang.classfile`) 분석 | `issue_msg_template_ko` |
| `warnings` | `70` | 아니오 | 큐레이션 복합 템플릿 + SonarQube 코어/플러그인 바이트코드 분석 경고 메시지 | `issue_msg_template_ko` (`rule_key='__analysis_warning__'`) |

## 입출력 파일 형식

| 커맨드 | 형식 | 스키마 |
| --- | --- | --- |
| `sync --settings-json` | JSON 또는 Gzip JSON (`JsonFileSupport.readJsonAny`, 64MiB 상한) | 설정 항목 배열(`[{ "key": "...", "category": "...", "name": "...", "description": "..." }]`) |
| `import-ui --in` | JSON (`JsonFileSupport.readJsonAny`) | `msg_key` -> 한국어 문자열 맵(`{ "key": "ko" }`); 공백 값은 건너뜀 |
| `extract-rules --out` | Gzip JSONL | 줄당 JSON 객체: `{ "id": "<seg_id>", "k": "title\|body\|comment", "t": "<source>" }` |
| `reconstruct-rules --in` | JSON 또는 Gzip JSON | `segment_id` -> 한국어 문자열 맵(`{ "seg_id": "ko" }`) |
| `extract-issues --out` | Gzip JSONL | 정밀 항목: `{ "id": "issue:<rule_key>\|<src_sha256>", "k": "issue", "r": "<rule_key>", "t": "<src_text>" }`<br>템플릿 항목: `{ "id": "tpl:<rule_key>\|<template_sha256>", "k": "template", "r": "<rule_key>", "t": "<src_template>" }` |
| `import-issues --in` | JSON 또는 Gzip JSON | `issue:<rule_key>\|<src_sha256>` 또는 `tpl:<rule_key>\|<template_sha256>` -> 한국어 문자열 맵 |
| `export-seed` / `import-seed` | Gzip JSONL | `ui_l10n_ko.jsonl.gz`, `rule_l10n_ko.jsonl.gz`, `issue_msg_template_ko.jsonl.gz` (`issue_msg_ko` 제외) |

## 표준 출력 요약 및 종료 코드

- **종료 코드 `0`**: 명령이 정상 완료되고 트랜잭션이 커밋됨.
- **0이 아닌 종료 코드**: 잘못된 커맨드/옵션(`IllegalArgumentException`), 데이터베이스 오류, 파일 또는 컨테이너 I/O 오류 발생.

표준 출력 예시:

```text
SonarQube version: 26.12.0.136340
[SYNC RULES] inserted=0 updated=0 unchanged=30942 deprecated=0
IMPORTED_UI count=320
EXTRACTED_SEGMENTS total=120 title=10 body=95 comment=15 uniqueHashes=40 fileSize=8192
RECONSTRUCTED hashes=40 status=[TRANSLATED=30942]
EXTRACTED_ISSUES total=15 exact=5 templates=10 fileSize=2048
IMPORTED_ISSUES exact=5 templates=10
EXPORTED ui=9660 (846033B) rules=30942 (7747026B) issueTemplates=2944 (334982B)
IMPORTED_SEED ui=9660 rules=30942 issueTemplates=2944
```
