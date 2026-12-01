# API and Database Schema Reference

[한국어](api-and-schema.ko.md) · [Documentation Index](../guide.md)

This document specifies gateway routing predicates, intercepted SonarQube API endpoints, proxy management endpoints, and the ANSI SQL schema in [`schema.sql`](../../src/main/resources/schema.sql).

## Gateway Routes

`GatewayRoutesConfig` registers three `RouterFunction<ServerResponse>` beans in precedence order:

| Route ID | Method & Path Predicate | Locale Trigger | Before Filters | After Filter |
| --- | --- | --- | --- | --- |
| `ko-l10n-index` | `GET /api/l10n/index` | Query parameter `locale` matching `(?i)^ko([_-].*)?$` | Remove `Accept-Encoding`, `If-None-Match`, `If-Modified-Since` headers; remove `ts` query parameter | JSON response transform via `ResponseTransformService` (bounded by `max-transform-bytes`) |
| `ko-l10n-transform` | `GET` on all paths returned by `ResponseTransformService.supportedRoutePaths()` | `Accept-Language` header matching `(?i).*ko.*` | Remove `Accept-Encoding` header | JSON response transform via `ResponseTransformService` |
| `sonarqube-passthrough` | Any path excluding `/_l10n/**` and `/actuator/**` | Any | Forward directly to `SONAR_L10N_UPSTREAM_URL` | None |

Non-JSON payloads, empty snapshots, and exceptions during response transformation trigger fail-open passthrough and return the original upstream body.

## Intercepted SonarQube Endpoints

| Endpoint | Transformer | Mutated JSON Fields | Intentional Exclusions |
| --- | --- | --- | --- |
| `/api/l10n/index` | `L10nIndexPayloadTransformer` | `effectiveLocale` (`"ko"`), `messages.*` (overlays `UI_CORE`, `UI_FRONTEND`, `SETTING`) | Untouched when `locale=en` or non-`ko*` |
| `/api/rules/show`, `/api/rules/search` | `RulesPayloadTransformer` | `rule.name`, `rule.htmlDesc` (`default` section), `rule.descriptionSections[].content` (context fallback to `""`), `rules[].*` | Unmatched keys pass through in English |
| `/api/issues/search`, `/api/issues/list` | `IssuesPayloadTransformer` | `rules[].name`, `issues[].message`, `issues[].messageFormattings`, `issues[].flows[].locations[].msg`, `msgFormattings` | `issues[].effort` (e.g. `5 min`) is left untranslated |
| `/api/hotspots/show`, `/api/hotspots/search` | `HotspotsPayloadTransformer` | `rule.name`, `rule.riskDescription`, `rule.vulnerabilityDescription`, `rule.fixRecommendations`, `message`, `messageFormattings`, `flows[]`, `hotspots[].message`, `hotspots[].messageFormattings` | Unmatched messages pass through in English |
| `/api/v2/dashboards`, `/api/v2/dashboards/**` | `DashboardsPayloadTransformer` | `name`, `description`, `layout` JSON `children[].name` and `children[].description` across root, `dashboards`, `builtInDashboards`, and `items` | User-created custom keys without `dashboard.*` rows |
| `/api/ce/analysis_status`, `/api/ce/task`, `/api/ce/component`, `/api/ce/activity` | `AnalysisWarningsPayloadTransformer` | `component.warnings[].message` (+ `messageFormattings`), `task`, `current`, `tasks[]`, and `queue[]` string arrays (`warnings[]`, `infoMessages[]`) | Unmatched warning strings pass through in English |

## Proxy Management Endpoints

### `POST /_l10n/reload`

Forces an immediate cache reload (`L10nCacheReloader.reload(true)`) and returns snapshot statistics.

- **Access restriction**: Enforces normalized-path matching and accepts only direct loopback callers (`127.0.0.1`, `::1`, or `0:0:0:0:0:0:0:1`) with no proxy forwarding headers (`Forwarded`, `X-Forwarded-For`, `X-Real-IP`, `X-Forwarded-Host`, `X-Forwarded-Proto`, `X-Forwarded-Port`, `X-Forwarded-Prefix`, `Via`, `True-Client-IP`, `CF-Connecting-IP`). All other callers receive HTTP `403` with `{"error":"Forbidden"}`.
- **Success (`200 OK`)**:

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

### Actuator Endpoints

Protected by the same direct-loopback and no-forwarding-header restriction:

- `GET /actuator/health`: Spring Boot health probe (`{"status":"UP"}`).
- `GET /actuator/info`: Application metadata endpoint.

## ANSI SQL Schema (`sonar_l10n_ko`)

Defined in [`schema.sql`](../../src/main/resources/schema.sql) using strict ANSI SQL without DBMS triggers, stored procedures, or user-defined functions.

### Tables

| Table | Primary Key | Key Columns | Indexes |
| --- | --- | --- | --- |
| `ui_l10n_ko` | `(msg_key)` | `source_type`, `category`, `src_sha256`, `src_text`, `ko_text`, `status`, `sonar_version`, `rgsn_dttm`, `modi_dttm` | `idx_ui_l10n_ko_status`, `idx_ui_l10n_ko_type_status` |
| `rule_l10n_ko` | `(rule_key, section_key, context_key)` | `language`, `src_sha256`, `src_text`, `ko_text`, `status`, `sonar_version`, `rgsn_dttm`, `modi_dttm` | `idx_rule_l10n_ko_status`, `idx_rule_l10n_ko_lang_status`, `idx_rule_l10n_ko_modi`, `idx_rule_l10n_ko_sha256` |
| `issue_msg_ko` | `(rule_key, src_sha256)` | `src_text`, `ko_text`, `status`, `sonar_version`, `rgsn_dttm`, `modi_dttm` | `idx_issue_msg_ko_status`, `idx_issue_msg_ko_modi` |
| `issue_msg_template_ko` | `(rule_key, template_sha256)` | `src_template`, `match_regex`, `ko_template`, `priority`, `status`, `sonar_version`, `rgsn_dttm`, `modi_dttm` | `idx_issue_msg_tpl_status`, `idx_issue_msg_tpl_modi` |
| `l10n_sync_log` | `(sync_id)` (`IDENTITY`) | `sonar_version`, `target_scope`, `inserted_cnt`, `updated_cnt`, `unchanged_cnt`, `deprecated_cnt`, `rgsn_dttm` | Primary key only |

### Status Values and Sentinel Keys

- **`status` lifecycle**: `PENDING` (newly inserted), `NEEDS_UPDATE` (`src_sha256` changed on sync), `TRANSLATED` (served by proxy cache), `DEPRECATED` (absent on latest sync).
- **`ui_l10n_ko.source_type`**: `UI_CORE`, `UI_FRONTEND`, `SETTING` (loaded into `uiMessages`), and `DASHBOARD` (loaded into `dashboards`).
- **Rule title sentinel**: `rule_l10n_ko.section_key = '__name__'` with `context_key = ''` stores translated rule titles (`ruleNames` in cache).
- **Template sentinel keys**: `issue_msg_template_ko.rule_key = '__analysis_warning__'` stores CE/scanner analysis warning templates; `rule_key = '*'` acts as cross-rule wildcard fallback in `IssueMessageTranslator`.
