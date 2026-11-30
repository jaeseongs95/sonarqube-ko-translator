# 동기화 및 번역 가이드

[English](sync-and-translate.md) · [문서 목차](../guide.ko.md)

이 가이드는 SonarQube Community Build 버전 변경 이후 추가·수정된 원문을 증분 동기화하고, 미번역 항목을 추출·번역·반영한 뒤 공개 시드 아카이브로 내보내는 절차를 설명합니다. CLI 옵션과 환경변수 전체 명세는 [CLI 레퍼런스](../reference/cli.ko.md) 및 [설정 레퍼런스](../reference/configuration.ko.md)를 참고하세요.

## 사전 요구사항

- 실행 중인 SonarQube 컨테이너(`SONAR_L10N_CONTAINER`) 및 HTTP API(`SONAR_L10N_API_URL`)
- SonarQube DB 읽기 전용 접속 정보(`SONAR_L10N_SONAR_DB_*`)
- `sonar_l10n_ko` DB 쓰기 권한 및 작업 디렉터리(`SONAR_L10N_WORK_DIR`) 접근 권한
- 호스트의 Docker CLI 실행 권한(`SONAR_L10N_DOCKER_BIN`)

## 작업 절차

1. 환경변수를 불러온 뒤 증분 동기화를 실행합니다. `sync --scope all`은 `ui`, `settings`(`--settings-json` 지정 시), `dashboards`, `rules`, `issues`를 처리하며, `issue-templates`와 `warnings`는 `all`에 포함되지 않으므로 별도로 지정합니다.

```bash
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar sync --scope all
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar sync --scope issue-templates
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar sync --scope warnings
```

2. PostgreSQL에서 테이블별 번역 대기 건수를 확인합니다.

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

3. 미번역 UI·설정·대시보드 키가 있으면 `{ "msg_key": "번역된 한국어" }` 형식의 JSON 파일을 작성해 반영합니다.

```bash
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar import-ui --in ui_translations.json
```

4. 미번역 규칙의 제목·HTML 설명·`<pre><code>` 주석 세그먼트를 추출하고 `{ "segment_id": "번역된 한국어" }` 매핑을 준비해 규칙 HTML로 재조립합니다.

```bash
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar extract-rules --out /tmp/rule_dom_segments.jsonl.gz
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar reconstruct-rules --in /tmp/rule_dom_translated.json.gz
```

5. 미번역 정확 매칭 이슈(`issue:` 접두사)와 `$1..$N` 템플릿(`tpl:` 접두사)을 추출해 번역 매핑을 반영합니다.

```bash
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar extract-issues --out /tmp/issue_msg_segments.jsonl.gz
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar import-issues --in /tmp/issue_msg_translated.json.gz
```

6. 공개 가능한 시드 아카이브를 내보낸 뒤 실행 중인 프록시 캐시를 갱신합니다(`export-seed`는 프로젝트별 식별자가 포함될 수 있는 `issue_msg_ko`를 제외합니다).

```bash
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar export-seed --out-dir ./seed
curl -s -X POST http://127.0.0.1:9000/_l10n/reload
```

## 결과 검증

모든 테이블에서 `PENDING` 및 `NEEDS_UPDATE` 건수가 `0`인지 확인하고 `l10n_sync_log`에 최신 SonarQube 버전 기준 이력이 기록되었는지 조회합니다.

```bash
psql -h 127.0.0.1 -p 5433 -U sonar -d sonar_l10n_ko -c "
  SELECT sync_id, sonar_version, target_scope, inserted_cnt, updated_cnt, unchanged_cnt, deprecated_cnt
  FROM l10n_sync_log ORDER BY sync_id DESC LIMIT 10;"
```

## 문제 해결

| 증상 | 원인 | 해결 방법 |
| --- | --- | --- |
| `sync` 실행 중 `docker cp` 권한 오류 발생 | Docker 소켓 또는 `SONAR_L10N_WORK_DIR` 권한 부족 | Docker 실행 권한이 있는 계정으로 실행하고 작업 디렉터리 쓰기 권한을 부여합니다 |
| `--scope=ui` 지정 시 `all`로 동작함 | `CliDispatcher`가 공백 구분 플래그(`--scope ui`)만 파싱함 | `sync --scope ui` 형태로 공백을 넣어 전달합니다 |
| 규칙 원문이 바뀐 것 같은데 `extract-rules`에 안 잡힘 | `src_sha256`이 기존 `TRANSLATED` 행과 동일함 | `sync --scope rules` 실행 후 실제 `rule_l10n_ko.status`를 확인합니다 |
| `$1..$N` 템플릿 치환 시 일부 인자가 누락됨 | `tpl:` 번역문에서 정규식 캡처 그룹 인덱스가 바뀌거나 빠짐 | 번역문 작성 시 원문과 동일한 `$1..$N` 플레이스홀더 번호를 유지합니다 |
