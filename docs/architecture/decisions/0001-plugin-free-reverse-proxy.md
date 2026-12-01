# ADR-0001: Plugin-Free Reverse-Proxy Localization

[한국어](0001-plugin-free-reverse-proxy.ko.md) · [Documentation Index](../../guide.md) · [ADR Index](README.md)

- **Status**: Accepted
- **Date**: 2026-11-30

## Context

In `v1.x`, Korean UI and settings localization relied on patching an external `sonar-l10n-ko-plugin` JAR inside SonarQube's `extensions/plugins/` directory and deploying it via a custom `build-jar` command. That approach coupled deployments to SonarQube's plugin loader, required maintaining third-party JAR builds alongside MIT-licensed proxy code, and forced container restarts whenever UI translations changed.

Inspection of SonarQube Community Build `26.11.0` confirmed that `/api/l10n/index` is the single locale-aware server endpoint consumed by the web UI bundle loader, which prefers server `messages` when `effectiveLocale` equals `"ko"`.

## Considered Options

1. **Continue patching and shipping an extended SonarQube plugin JAR** — Works inside SonarQube's `DefaultI18n`, but couples releases to plugin APIs, third-party JAR artifacts, and container restarts.
2. **Intercept `/api/l10n/index?locale=ko*` in the reverse proxy** — Serves original `UI_CORE`, `UI_FRONTEND`, and `SETTING` translations directly from PostgreSQL and `CacheSnapshot`, strips `ts` to avoid stale `304 Not Modified` responses after cache reloads, and leaves `?locale=en` untouched.

## Decision Outcome

Chosen option: **Option 2 (Reverse-proxy `/api/l10n/index` interception)**, because it eliminates plugin JAR distribution completely, enables live UI translation reloads via `POST /_l10n/reload` without restarting SonarQube, and isolates `?locale=en` requests cleanly.

## Consequences

- **Positive**: Zero custom SonarQube plugins required; original MIT-licensed UI and settings translations update dynamically without restarting SonarQube.
- **Negative / Trade-offs**: Removed `build-jar`, `PluginJarBuilderService`, and `SONAR_L10N_*_JAR` configuration keys; `v1.x` operators must delete legacy `sonar-l10n-ko-plugin-*.jar` files during upgrade.
