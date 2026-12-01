# ADR-0003: 순수 ANSI SQL 스키마 및 검증된 파서 라이브러리 채택

[English](0003-strict-ansi-sql-and-proven-parsers.md) · [문서 목차](../../guide.ko.md) · [ADR 목록](README.ko.md)

- **상태**: Accepted
- **날짜**: 2026-11-30

## 배경

데이터베이스 계층은 운영 PostgreSQL 환경과 자동화된 단위·통합 테스트 환경 모두에서 동작해야 합니다. 벤더 전용 SQL 구문(`INSERT ... ON CONFLICT`), PostgreSQL 트리거, 저장 함수 또는 직접 구현한 HTML/JS/바이트코드 파서는 교차 DB 테스트를 어렵게 만들고 예외 입력이나 이스케이프 시퀀스에서 파싱 결함을 유발하기 쉽습니다.

## 검토한 대안

1. **PostgreSQL 전용 upsert SQL·트리거 및 자체 정규식 파서 작성** — 테스트가 외부 PostgreSQL/Docker에 종속되며 `<code>` 태그, 코드 구문 또는 문자열 리터럴이 손상될 위험이 큽니다.
2. **순수 ANSI SQL(`MERGE INTO`, `IDENTITY`, `TIMESTAMP WITH TIME ZONE`, 트리거·프로시저·함수 배제)과 검증된 JVM 라이브러리 결합** — H2 인메모리 DB와 PostgreSQL에서 동일하게 동작하며, HTML5 DOM 파싱은 Jsoup, 소스 코드 주석 렉싱은 RSyntaxTextArea, JS AST 파싱은 Mozilla Rhino, 바이트코드 분석은 JDK 25 `java.lang.classfile`에 위임합니다.

## 결정 결과

**대안 2(순수 ANSI SQL 및 검증된 라이브러리)** 를 채택합니다. 외부 컨테이너 없이 H2 인메모리 환경에서 PostgreSQL과 동일한 스키마·시드 로직을 결정적으로 검증할 수 있고 취약한 자체 파서 구현을 피할 수 있습니다.

## 결과 및 영향

- **긍정적 영향**: Docker나 외부 DB 없이 전체 테스트 스위트를 실행할 수 있으며 HTML 구조, 다국어 코드 주석, Java 바이트코드 문자열 패턴을 안정적으로 추출합니다.
- **부정적 영향 / 트레이드오프**: `jsoup`, `rsyntaxtextarea`, `rhino` 의존성으로 인해 배포 JAR 크기가 소폭 증가하며 Java 25 버전에 맞춘 의존성 버전 관리가 필요합니다.
