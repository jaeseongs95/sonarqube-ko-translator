# ADR-0005: 과거 릴리즈 소급 리태깅의 소스·매니페스트 버전 경계 명문화

[문서 목차](../../guide.md) · [ADR 목록](README.md)

- **상태**: Accepted (Supersedes [ADR-0004](0004-sonarqube-aligned-release-versioning.md))
- **날짜**: 2026-12-06

## 배경

[ADR-0004](0004-sonarqube-aligned-release-versioning.md)는 SonarQube 대상 버전 연동형 4자리 버전 체계(`YY.M.FEATURE.PATCH`, 태그 `vYY.M.FEATURE.PATCH`)를 채택하면서 기존 릴리즈(`v26.11.0.0`~`v26.11.3.4`)의 태그·릴리즈 노트·배포 산출물 명칭도 함께 통일하기로 결정했습니다.

이 전환 작업은 공개 Git 커밋 이력 재작성 금지 방침 아래 수행되었으므로, 과거 9개 릴리즈 커밋(`ac1b3c3`~`6d4bc34`)과 당시 빌드된 JAR 바이너리 바이트는 수정하지 않은 채 Git 태그와 GitHub Release 자산 외부 파일명·`SHA256SUMS.txt`만 새 체계로 전환되었습니다. 그 결과 `v26.11.0.0`~`v26.11.3.4` 태그 커밋의 `build.gradle.kts` `version`과 배포 JAR 내부 `META-INF/MANIFEST.MF`의 `Implementation-Version`은 구 버전(`1.0.0`~`2.0.4`)으로 남아 있으며, 이 경계가 문서에 명시되지 않으면 모든 태그에서 소스·매니페스트 버전까지 4자리 체계와 일치하는 것으로 오해할 수 있습니다. 또한 승인(`Accepted`)된 ADR의 결정 범위를 보완할 때는 기존 ADR 본문을 직접 고치지 않고 신규 ADR로 대체(`Supersedes`)하는 불변 이력 원칙을 지켜야 합니다.

## 검토한 대안

1. **과거 9개 릴리즈 커밋 및 배포 JAR를 재작성·재빌드하여 내부 버전까지 변경** — 모든 태그의 `MANIFEST.MF`까지 4자리 버전으로 맞출 수 있으나, 이미 배포·검증된 커밋 해시와 기존 바이너리의 SHA-256 체크섬이 모두 바뀌어 공개 이력 보존 원칙과 무결성 검증 연속성을 훼손합니다.
2. **커밋·바이너리 불변성을 유지하고 `v26.11.0.0`~`v26.11.3.4`의 소급 리태깅 경계를 정본 문서에 명시 (`v26.12.0.0+` 완전 일치)** — [ADR-0004](0004-sonarqube-aligned-release-versioning.md)의 4자리 버전 체계 자체는 그대로 계승하되, 과거 9개 릴리즈는 무재작성 소급 리태깅 대상이므로 내부 `build.gradle.kts`·`MANIFEST.MF` 버전이 `1.0.0`~`2.0.4`임을 정본 레퍼런스에 명문화하고 `v26.12.0.0` 이후 모든 릴리즈에서 태그·소스·매니페스트·파일명 완전 일치를 강제합니다.

## 결정 결과

**대안 2**를 채택하여 [ADR-0004](0004-sonarqube-aligned-release-versioning.md)를 보완·대체(`Supersedes`)합니다.

- 4자리 버전 형식(`<SQ_YY>.<SQ_M>.<FEATURE>.<PATCH>`)과 증분 규칙은 그대로 유지합니다.
- `v26.11.0.0`~`v26.11.3.4` 9개 소급 전환 태그의 내부 `build.gradle.kts` `version` 및 `META-INF/MANIFEST.MF` `Implementation-Version`(`1.0.0`~`2.0.4`) 대응표를 [버전 체계 레퍼런스](../../reference/versioning.md)에 명시합니다.
- `v26.12.0.0`부터 발행되는 모든 릴리즈는 Git 태그, `build.gradle.kts` `version`, 배포 JAR 파일명, `META-INF/MANIFEST.MF` `Implementation-Version`이 1:1로 일치해야 합니다.
- 승인(`Accepted`)된 ADR의 결정 사항을 변경·보완할 때는 기존 ADR 본문을 수정하지 않고 신규 ADR을 추가해 `Supersedes` 관계로 연결합니다.

## 결과 및 영향

- **긍정적 영향**:
  - 과거 배포 바이너리의 SHA-256 해시와 Git 커밋 해시를 보존하면서도 소스·매니페스트 버전을 확인하는 운영자·감사자에게 정확한 버전 대응 기준을 제공합니다.
  - ADR 이력의 불변성과 정본 문서(`docs/reference/versioning.md`)의 사실 정합성이 함께 유지됩니다.
- **부정적 영향 / 트레이드오프**:
  - `v26.11.0.0`~`v26.11.3.4` JAR의 `META-INF/MANIFEST.MF`를 직접 조회하는 도구는 외부 파일명 대신 구 버전 문자열(`1.0.0`~`2.0.4`)을 보게 되므로 매핑표를 함께 참조해야 합니다.
