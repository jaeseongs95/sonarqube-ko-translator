# ADR-0003: Strict ANSI SQL Schema and Proven Parser Libraries

[한국어](0003-strict-ansi-sql-and-proven-parsers.ko.md) · [Documentation Index](../../guide.md) · [ADR Index](README.md)

- **Status**: Accepted
- **Date**: 2026-11-30

## Context

Database operations span both production PostgreSQL deployments and automated unit/integration test suites. Vendor-specific SQL syntax (`INSERT ... ON CONFLICT`), PostgreSQL triggers, stored functions, and hand-rolled HTML/JS/bytecode parsers complicate cross-database testing and introduce subtle parsing bugs on malformed markup or escape sequences.

## Considered Options

1. **PostgreSQL-specific upsert SQL, triggers, and custom regex parsers** — Tightly couples tests to live PostgreSQL/Docker and risks corrupting `<code>` tags, code syntax, or string literals.
2. **Strict ANSI SQL (`MERGE INTO`, `IDENTITY`, `TIMESTAMP WITH TIME ZONE`, zero triggers/procedures/functions) paired with proven JVM libraries** — Runs identically on H2 ANSI mode and PostgreSQL while delegating HTML5 DOM parsing to Jsoup, source lexing to RSyntaxTextArea, JS AST parsing to Mozilla Rhino, and bytecode inspection to JDK 25 `java.lang.classfile`.

## Decision Outcome

Chosen option: **Option 2 (Strict ANSI SQL and proven libraries)**, because it enables full schema and seed tests to run deterministically in-memory on H2 while matching PostgreSQL behavior, and eliminates fragile hand-written parsers.

## Consequences

- **Positive**: Full test suites run without Docker or external database containers; HTML structure, multi-language code comments, and Java bytecode string patterns are parsed accurately.
- **Negative / Trade-offs**: Dependencies (`jsoup`, `rsyntaxtextarea`, `rhino`) add modest JAR size and require explicit version maintenance alongside Java 25.
