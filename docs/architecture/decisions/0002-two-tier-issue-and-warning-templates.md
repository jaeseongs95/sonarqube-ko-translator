# ADR-0002: Two-Tier Issue, Hotspot, and Warning Templates with Public Seed Exclusion

[한국어](0002-two-tier-issue-and-warning-templates.ko.md) · [Documentation Index](../../guide.md) · [ADR Index](README.md)

- **Status**: Accepted
- **Date**: 2026-11-30

## Context

Issue messages, security hotspot descriptions, flow steps, and Compute Engine analysis warnings contain dynamic identifiers (variable names, class paths, file counts) and rely on `messageFormattings` character indices to render inline `<code>` highlights. Exact-string caching alone misses newly scanned projects, while exporting observed `issue_msg_ko` rows into public seed archives risks exposing private project identifiers.

## Considered Options

1. **Exact-string lookup only (`issue_msg_ko`)** — Fast lookup, but fails on unseen variable names or new projects and cannot safely populate portable seeds.
2. **Two-tier translation (`issue_msg_ko` exact + `issue_msg_template_ko` `$1..$N` regex templates) with Tier 3 fail-open and `export-seed` exclusion** — Extracts parameterized templates directly from analyzer and core JAR bytecode (`java.lang.classfile`), recalculates `messageFormattings` character offsets on translated strings, and excludes `issue_msg_ko` from `export-seed`.

## Decision Outcome

Chosen option: **Option 2 (Two-tier translation with public seed exclusion)**, because parameterized `$1..$N` templates localize dynamic messages across unseen repositories cleanly while keeping public seed packs free of project-specific text.

## Consequences

- **Positive**: New projects receive localized issue messages, execution flows, hotspots, and CE/scanner warnings immediately from `issue_msg_template_ko.jsonl.gz` with aligned inline formatting highlights.
- **Negative / Trade-offs**: Template authors must preserve `$1..$N` placeholder indices, and `sync --scope issue-templates` / `sync --scope warnings` must be invoked explicitly after major SonarQube upgrades.
