# API 및 DB 스키마 레퍼런스

[English](api-and-schema.md) · [문서 목차](../guide.ko.md)

이 문서는 게이트웨이 라우트 우선순위, 치환 대상 SonarQube API 엔드포인트, 프록시 관리 API, [`schema.sql`](../../src/main/resources/schema.sql)에 정의된 ANSI SQL 스키마를 명세합니다.

## 게이트웨이 라우트 규칙

`GatewayRoutesConfig`는 아래 세 가지 `RouterFunction<ServerResponse>` 빈을 우선순위 순서대로 등록합니다.

| 라우트 ID | 메서드 및 경로 조건 | 로케일 트리거 | 사전 필터 | 사후 필터 |
| --- | --- | --- | --- | --- |
| `ko-l10n-index` | `GET /api/l10n/index` | 쿼리 파라미터 `locale`이 `(?i)^ko([_-].*)?$`와 일치 | `Accept-Encoding`, `If-None-Match`, `If-Modified-Since` 헤더 제거, `ts` 쿼리 파라미터 제거 | `ResponseTransformService`를 통한 JSON 응답 변환(`max-transform-bytes` 한도 적용) |
| `ko-l10n-transform` | `ResponseTransformService.supportedRoutePaths()`의 모든 `GET` 경로 | `Accept-Language` 헤더가 `(?i).*ko.*`와 일치 | `Accept-Encoding` 헤더 제거 | `ResponseTransformService`를 통한 JSON 응답 변환 |
| `sonarqube-passthrough` | `/_l10n/**`와 `/actuator/**`를 제외한 모든 경로 | 제한 없음 | `SONAR_L10N_UPSTREAM_URL`로 직접 전달 | 없음 |

비JSON 응답, 빈 스냅샷, 변환 중 예외가 발생하면 Fail-open으로 동작해 업스트림 원문 본문을 그대로 반환합니다.

## 치환 대상 SonarQube 엔드포인트

| 엔드포인트 | 변환기 | 치환되는 JSON 필드 | 의도적 제외 항목 |
| --- | --- | --- | --- |
| `/api/l10n/index` | `L10nIndexPayloadTransformer` | `effectiveLocale` (`"ko"`), `messages.*` (`UI_CORE`, `UI_FRONTEND`, `SETTING` 병합) | `locale=en` 등 비한국어 요청은 원문 유지 |
| `/api/rules/show`, `/api/rules/search` | `RulesPayloadTransformer` | `rule.name`, `rule.htmlDesc`(`default` 섹션), `rule.descriptionSections[].content`(컨텍스트 미매칭 시 `""` 폴백), `rules[].*` | 미번역 키는 영문 원문 유지 |
| `/api/issues/search`, `/api/issues/list` | `IssuesPayloadTransformer` | `rules[].name`, `issues[].message`, `issues[].messageFormattings`, `issues[].flows[].locations[].msg`, `msgFormattings` | `issues[].effort`(`5 min` 등)는 의도적으로 미치환 |
| `/api/hotspots/show`, `/api/hotspots/search` | `HotspotsPayloadTransformer` | `rule.name`, `rule.riskDescription`, `rule.vulnerabilityDescription`, `rule.fixRecommendations`, `message`, `messageFormattings`, `flows[]`, `hotspots[].message`, `hotspots[].messageFormattings` | 미매칭 메시지는 영문 원문 유지 |
| `/api/v2/dashboards`, `/api/v2/dashboards/**` | `DashboardsPayloadTransformer` | 루트·`dashboards`·`builtInDashboards`·`items` 내 `name`, `description`, `layout` JSON의 `children[].name`·`children[].description` | `dashboard.*` 행이 없는 사용자 생성 대시보드 |
| `/api/ce/analysis_status`, `/api/ce/task`, `/api/ce/component`, `/api/ce/activity` | `AnalysisWarningsPayloadTransformer` | `component.warnings[].message`(+ `messageFormattings`), `task`·`current`·`tasks[]`·`queue[]` 내부 `warnings[]`·`infoMessages[]` | 미매칭 경고 문자열은 영문 원문 유지 |

## 프록시 관리 엔드포인트

### `POST /_l10n/reload`

즉시 캐시 재적재(`L10nCacheReloader.reload(true)`)를 수행하고 스냅샷 통계를 반환합니다.

- **접근 제어**: 정규화된 경로 비교와 함께 프록시 전달 헤더(`Forwarded`, `X-Forwarded-For`, `X-Real-IP`, `X-Forwarded-Host`, `X-Forwarded-Proto`, `X-Forwarded-Port`, `X-Forwarded-Prefix`, `Via`, `True-Client-IP`, `CF-Connecting-IP`)가 없는 직접 루프백 요청(`127.0.0.1`, `::1`, `0:0:0:0:0:0:0:1`)만 허용합니다. 그 외 요청은 HTTP `403`과 `{"error":"Forbidden"}`을 반환합니다.
- **성공 응답 (`200 OK`)**:

```json
{
  "reloaded": true,
  "ruleNames": 11895,
  "ruleSections": 18945,
  "dashboards": 17,
  "uiMessages": 9375,
  "issueMessages": 0,
  "issueTemplates": 1835
}
```

### Actuator 엔드포인트

동일한 직접 루프백 및 전달 헤더 차단 정책이 적용됩니다.

- `GET /actuator/health`: Spring Boot 헬스 프로브 (`{"status":"UP"}`)
- `GET /actuator/info`: 애플리케이션 정보 엔드포인트

## ANSI SQL 스키마 (`sonar_l10n_ko`)

[`schema.sql`](../../src/main/resources/schema.sql)에 정의되어 있으며 DBMS 트리거·스토어드 프로시저·사용자 정의 함수 없이 표준 ANSI SQL만 사용합니다.

### 테이블 정의

| 테이블 | 기본키 (PK) | 주요 컬럼 | 인덱스 |
| --- | --- | --- | --- |
| `ui_l10n_ko` | `(msg_key)` | `source_type`, `category`, `src_sha256`, `src_text`, `ko_text`, `status`, `sonar_version`, `rgsn_dttm`, `modi_dttm` | `idx_ui_l10n_ko_status`, `idx_ui_l10n_ko_type_status` |
| `rule_l10n_ko` | `(rule_key, section_key, context_key)` | `language`, `src_sha256`, `src_text`, `ko_text`, `status`, `sonar_version`, `rgsn_dttm`, `modi_dttm` | `idx_rule_l10n_ko_status`, `idx_rule_l10n_ko_lang_status`, `idx_rule_l10n_ko_modi`, `idx_rule_l10n_ko_sha256` |
| `issue_msg_ko` | `(rule_key, src_sha256)` | `src_text`, `ko_text`, `status`, `sonar_version`, `rgsn_dttm`, `modi_dttm` | `idx_issue_msg_ko_status`, `idx_issue_msg_ko_modi` |
| `issue_msg_template_ko` | `(rule_key, template_sha256)` | `src_template`, `match_regex`, `ko_template`, `priority`, `status`, `sonar_version`, `rgsn_dttm`, `modi_dttm` | `idx_issue_msg_tpl_status`, `idx_issue_msg_tpl_modi` |
| `l10n_sync_log` | `(sync_id)` (`IDENTITY`) | `sonar_version`, `target_scope`, `inserted_cnt`, `updated_cnt`, `unchanged_cnt`, `deprecated_cnt`, `rgsn_dttm` | 기본키 인덱스만 사용 |

### 상태 값 및 센티넬 키

- **`status` 수명주기**: `PENDING`(신규 삽입), `NEEDS_UPDATE`(동기화 시 `src_sha256` 변경), `TRANSLATED`(프록시 캐시 제공 대상), `DEPRECATED`(최신 동기화 대상에서 제외됨).
- **`ui_l10n_ko.source_type`**: `UI_CORE`, `UI_FRONTEND`, `SETTING`(`uiMessages` 맵에 적재), `DASHBOARD`(`dashboards` 맵에 적재).
- **규칙 제목 센티넬**: `rule_l10n_ko.section_key = '__name__'` 및 `context_key = ''` 행에 한국어 규칙 제목을 저장하며 캐시 `ruleNames`에 적재됩니다.
- **템플릿 센티넬 키**: `issue_msg_template_ko.rule_key = '__analysis_warning__'`은 CE·스캐너 분석 경고 템플릿을, `rule_key = '*'`은 `IssueMessageTranslator`의 전체 규칙 폴백 와일드카드 템플릿을 나타냅니다.
