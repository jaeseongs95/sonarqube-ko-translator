# 아키텍처 결정 기록 (ADR)

[문서 목차](../../guide.md)

이 목록은 `sonarqube-ko-translator`의 주요 아키텍처 결정을 기록합니다. 승인(`Accepted`)된 ADR은 불변 이력으로 유지하며, 결정이 변경·보완될 경우 새 번호의 ADR을 추가해 `Supersedes` 관계로 연결합니다.

| 번호 | 제목 | 상태 | 날짜 |
| --- | --- | --- | --- |
| [ADR-0001](0001-plugin-free-reverse-proxy.md) | 플러그인 비의존 리버스 프록시 로컬라이제이션 | Accepted | 2026-11-30 |
| [ADR-0002](0002-two-tier-issue-and-warning-templates.md) | 2계층 이슈·핫스팟·분석 경고 템플릿 및 공개 시드 격리 | Accepted | 2026-11-30 |
| [ADR-0003](0003-strict-ansi-sql-and-proven-parsers.md) | 순수 ANSI SQL 스키마 및 검증된 파서 라이브러리 채택 | Accepted | 2026-11-30 |
| [ADR-0004](0004-sonarqube-aligned-release-versioning.md) | SonarQube 대상 버전 연동형 4자리 릴리즈 버전 체계 채택 | Superseded by [ADR-0005](0005-retroactive-retagging-manifest-boundary.md) | 2026-12-06 |
| [ADR-0005](0005-retroactive-retagging-manifest-boundary.md) | 과거 릴리즈 소급 리태깅의 소스·매니페스트 버전 경계 명문화 | Accepted | 2026-12-06 |
