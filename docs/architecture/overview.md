# Architecture and Trust Boundaries

[한국어](overview.ko.md) · [Documentation Index](../guide.md)

This document explains why `sonarqube-ko-translator` uses an offline reverse-proxy architecture, how each localization pipeline preserves structural safety, and what trust boundaries isolate runtime traffic from SonarQube internals. For endpoint schemas and table columns, see the [API and Database Schema Reference](../reference/api-and-schema.md).

## Context

SonarQube Community Build `26.11.0` uses a single locale-aware API action (`/api/l10n/index`) for frontend UI bundles while passing `Locale.ENGLISH` internally for rules, issues, security hotspots, and Compute Engine analysis warnings. Patching SonarQube's server JARs or embedding a third-party language plugin couples deployments to plugin APIs and upstream upgrades. Instead, `sonarqube-ko-translator` intercepts HTTP JSON responses in front of SonarQube while leaving upstream containers unmodified.

## Component Overview

```mermaid
flowchart LR
    browser["Browser (locale=ko / Accept-Language: ko)"] --> gateway["GatewayRoutesConfig (127.0.0.1:9000)"]
    cliClient["API Client / CLI (English passthrough)"] --> gateway
    gateway --> indexTx["L10nIndexPayloadTransformer"]
    gateway --> apiTx["ApiPayloadTransformer Implementations"]
    gateway --> upstream["Upstream SonarQube (127.0.0.1:9001)"]
    indexTx --> transformSvc["ResponseTransformService"]
    apiTx --> transformSvc
    transformSvc --> cache["L10nCacheService (AtomicReference Snapshot)"]
    cache --> db["PostgreSQL (sonar_l10n_ko)"]
    admin["Admin Endpoint (POST /_l10n/reload)"] --> cache
```

## Request Routing and Extension Points

`GatewayRoutesConfig` separates localization routing from general traffic:

1. **Bundle overlay route (`ko-l10n-index`)**: Matches `GET /api/l10n/index` only when the `locale` query parameter matches `(?i)^ko([_-].*)?$`. It strips `Accept-Encoding` (so response bodies can be decoded and rewritten cleanly) and removes the `ts` cache-buster query parameter so conditional browser requests do not receive stale upstream `304 Not Modified` responses after proxy cache updates. Requests specifying `?locale=en` skip this route and receive untouched English upstream output.
2. **Locale-header route (`ko-l10n-transform`)**: Matches `GET` requests for rule, issue, hotspot, dashboard, and CE warning endpoints only when `Accept-Language` matches `(?i).*ko.*`. Automated scanners and English API consumers pass through unmodified.
3. **Fail-open pipeline (`ResponseTransformService`)**: Dispatches parsed JSON payloads (bounded by `SONAR_L10N_MAX_TRANSFORM_BYTES`, defaulting to `33554432` bytes) across registered `ApiPayloadTransformer` beans (Open/Closed Principle). Non-JSON payloads, oversized bodies, empty snapshots, or unexpected parse exceptions return the untouched upstream response body.

## Localization Pipelines

### UI and Settings Overlay

`L10nIndexPayloadTransformer` inspects the upstream `/api/l10n/index` JSON object, sets `effectiveLocale` to `"ko"`, and merges `UI_CORE`, `UI_FRONTEND`, and `SETTING` entries from `CacheSnapshot.uiMessages()`. Commercial or plugin keys absent from `uiMessages` fall back to upstream strings rather than missing-key errors.

### Rule HTML DOM and Code Comment Pipeline

`HtmlRuleDomService` parses rule descriptions into an HTML5 DOM with Jsoup 1.24.1 rather than string regexes:

- Prose nodes are hashed (`src_sha256`) and replaced while keeping semantic markup (`<code>`, `<a>`, `<pre>`) intact.
- `<pre><code>` blocks across 21 supported languages are tokenized with RSyntaxTextArea 4.0.2 so only language comments (such as `// Noncompliant` and `// Compliant`) are extracted and translated without corrupting executable syntax.

### Three-Tier Issue, Hotspot, and Warning Translation

`IssueMessageTranslator` evaluates messages in three tiers:

1. **Tier 1 (Exact Lookup)**: Checks `issue_msg_ko` keyed by `(rule_key, src_text)`, falling back to wildcard `('*', src_text)`.
2. **Tier 2 (Template Matching)**: Matches compiled `Pattern` entries from `issue_msg_template_ko` (ordered by ascending `priority` and descending `src_template` length) for `(rule_key)` and wildcard `'*'`, substituting `$1..$N` capture groups into `ko_template`.
3. **Tier 3 (Fail-Open Passthrough)**: Returns the upstream English message unchanged if no exact or template rule matches.

For both Tier 1 and Tier 2, `IssueMessageTranslator.remapFormattings` recalculates character offsets (`start`, `end`, `type`) inside `messageFormattings` and `flows[].locations[].msgFormattings` using matched capture spans so inline code highlights stay aligned with Korean word order.

## Atomic In-Memory Caching

`L10nCacheService` holds an immutable `CacheSnapshot` record inside an `AtomicReference`. On `ApplicationReadyEvent` and every `SONAR_L10N_RELOAD_INTERVAL_MS` interval, a lightweight `UNION ALL` `MAX(modi_dttm)` query checks whether any `TRANSLATED` row changed across all four tables. When unmodified, reload exits early with zero allocations; when updated or forced via `POST /_l10n/reload`, it builds a new immutable snapshot and swaps the reference atomically.

## Trust Boundaries

- **Loopback default binding**: The proxy listens on `127.0.0.1:9000` by default; TLS termination belongs to an external reverse proxy such as Nginx.
- **Admin and actuator endpoint isolation**: `/_l10n/**` (including `POST /_l10n/reload`) and `/actuator/**` are protected at both Tomcat valve and Servlet filter levels using normalized path matching, real socket remote address checks, and rejection of reverse-proxy forwarding headers (`403 Forbidden`).
- **Bounded response buffering**: `GatewayRoutesConfig` enforces `SONAR_L10N_MAX_TRANSFORM_BYTES` (default `33554432` bytes) before buffering upstream JSON payloads in memory, streaming oversized bodies through untouched.
- **Zero runtime external egress**: Runtime translation executes purely against local PostgreSQL and in-memory snapshots with zero calls to external translation APIs.
- **Credential and data isolation**: `sonar_l10n_ko` credentials live in a mode-`600` `.env` file, `sync` queries SonarQube's database read-only, and `export-seed` omits `issue_msg_ko` to avoid exposing project-specific issue text or identifiers in public seed packs.

## Design Trade-offs

- **Proxy over language plugin**: Eliminates plugin ABI breakage and LGPL-3 coupling at the cost of running an additional JVM reverse proxy alongside SonarQube.
- **Deliberate `issue.effort` exclusion**: SonarQube's web client parses effort values (`5 min`, `10 min`) directly with `/[a-zA-Z]+/g`; leaving JSON `effort` values in English prevents unit loss while UI labels (`work_duration.*`) are translated.
- **Architecture Decision Records**: See [ADR Index](decisions/README.md) for detailed context behind [ADR-0001](decisions/0001-plugin-free-reverse-proxy.md), [ADR-0002](decisions/0002-two-tier-issue-and-warning-templates.md), and [ADR-0003](decisions/0003-strict-ansi-sql-and-proven-parsers.md).
