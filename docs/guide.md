# 문서 목차

[README](../README.md)

이 문서 모음은 Diátaxis 프레임워크를 따르며, 각 문서는 단계별 학습, 실무 과업 해결, 정확한 명세 조회, 설계 배경 이해 중 하나의 목적에만 집중합니다.

## 튜토리얼 (따라 하며 배우기)

- [시작하기](tutorials/getting-started.md) — 릴리즈 아티팩트 다운로드부터 시드 적재, 프록시 기동, 한국어 응답 검증까지 한 번에 실습합니다.

## 실전 가이드 (특정 과업 해결)

- [운영 가이드](guides/operations.md) — `systemd` 서비스 등록, Nginx TLS 연동, 캐시 즉시 갱신, 백업·복구, 장애 대응 절차를 안내합니다.
- [동기화 및 번역 가이드](guides/sync-and-translate.md) — SonarQube 버전 업그레이드 후 증분 동기화, 세그먼트 추출·재조립, 번역 반영, 시드 내보내기 절차를 다룹니다.
- [마이그레이션 가이드 (플러그인 병행 → 비의존)](guides/migration.md) — 기존 `v26.11.0.0`~`v26.11.2.0` 언어 플러그인 JAR를 제거하고 플러그인 비의존 프록시 구조(`v26.11.3.0+`)로 전환합니다.

## 레퍼런스 (정확한 기술 명세)

- [CLI 레퍼런스](reference/cli.md) — 서브커맨드, 플래그 형식, `sync` 스코프, 입출력 파일 형식, 표준 출력 요약을 정의합니다.
- [설정 레퍼런스](reference/configuration.md) — 환경변수, Spring 속성 매핑, 기본값, 적용 범위를 명세합니다.
- [API 및 DB 스키마 레퍼런스](reference/api-and-schema.md) — 게이트웨이 라우트 우선순위, 치환 대상 엔드포인트, 관리 API, ANSI SQL 스키마를 명세합니다.
- [버전 체계 레퍼런스](reference/versioning.md) — SonarQube 대상 버전 연동형 4자리 릴리즈 형식(`YY.M.FEATURE.PATCH`)과 증분 규칙을 정의합니다.

## 개념 및 아키텍처 (설계 배경 이해)

- [아키텍처 및 신뢰 경계](architecture/overview.md) — 요청 라우팅, UI 오버레이, DOM·주석 파이프라인, 3계층 이슈 번역 모델, 원자적 캐시, 보안 경계를 설명합니다.
- [아키텍처 결정 기록 (ADR)](architecture/decisions/README.md) — 플러그인 의존성 제거, 이슈 템플릿 체계, 순수 ANSI SQL 및 검증 라이브러리 채택, 릴리즈 버전 체계 결정 이력을 모아 둡니다.
- [보안 정책](../SECURITY.md) — 지원 버전 라인, 책임 있는 공개 타임라인 및 비공개 취약점 제보 방법을 안내합니다.
