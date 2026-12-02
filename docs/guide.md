# Documentation Index

[한국어](guide.ko.md) · [README](../README.en.md)

This documentation follows the Diátaxis framework so every page serves one purpose: learning step by step, solving an operational task, looking up an exact specification, or understanding architectural decisions.

## Tutorials

- [Getting Started](tutorials/getting-started.md) — Download release artifacts, load pre-translated seeds, start the proxy, and verify Korean localization end to end.

## How-to Guides

- [Operations Guide](guides/operations.md) — Run with `systemd`, front with Nginx TLS, reload the cache, back up data, and troubleshoot runtime issues.
- [Sync and Translation Guide](guides/sync-and-translate.md) — Synchronize incremental SonarQube changes, extract untranslated items, import translations, and export public seeds.
- [Migration Guide (v1.x to v2.0)](guides/migration.md) — Remove the legacy language plugin JAR and transition an existing deployment to the plugin-free proxy.

## Reference

- [CLI Reference](reference/cli.md) — Subcommands, flag syntax, `sync` scopes, file formats, and stdout summaries.
- [Configuration Reference](reference/configuration.md) — Environment variables, Spring properties, defaults, and runtime scopes.
- [API and Database Schema Reference](reference/api-and-schema.md) — Gateway routes, intercepted SonarQube endpoints, admin endpoint, and ANSI SQL schema.

## Explanation and Architecture

- [Architecture and Trust Boundaries](architecture/overview.md) — Request routing, UI overlay, DOM/comment pipeline, three-tier issue translation, atomic caching, and security boundaries.
- [Architecture Decision Records](architecture/decisions/README.md) — Immutable design decisions covering plugin removal, template-based translation, and ANSI SQL compliance.
- [Security Policy](../SECURITY.en.md) — Supported release lines, coordinated disclosure timeline, and private vulnerability reporting.
