# 버전 체계 레퍼런스

[문서 목차](../guide.md)

이 문서는 `sonarqube-ko-translator`의 공식 릴리즈 버전 형식, 자리별 증분 규칙, 배포 산출물 명명 규약 및 과거 소급 전환 릴리즈의 버전 경계에 대한 단일 정본입니다. 채택 배경과 결정 이력은 [ADR-0004](../architecture/decisions/0004-sonarqube-aligned-release-versioning.md) 및 [ADR-0005](../architecture/decisions/0005-retroactive-retagging-manifest-boundary.md)를 참고하세요.

## 버전 형식

```text
<SQ_YY>.<SQ_M>.<FEATURE>.<PATCH>
```

- **Git 태그**: `v<SQ_YY>.<SQ_M>.<FEATURE>.<PATCH>` (예: `v26.12.0.0`)
- **배포 JAR 파일명**: `sonarqube-ko-translator-<SQ_YY>.<SQ_M>.<FEATURE>.<PATCH>.jar` (예: `sonarqube-ko-translator-26.12.0.0.jar`)
- **Gradle `version` 및 `META-INF/MANIFEST.MF` (`Implementation-Version`)**: `v26.12.0.0` 이후 모든 릴리즈에서 태그(`v` 제외) 및 배포 JAR 파일명 버전과 1:1로 일치합니다(`v26.11.0.0`~`v26.11.3.4` 소급 전환 예외는 아래 [소급 전환 릴리즈의 소스·매니페스트 버전 경계](#소급-전환-릴리즈의-소스매니페스트-버전-경계) 참고).

| 자리 | 이름 | 값 범위 | 의미 |
| --- | --- | --- | --- |
| 1 | `SQ_YY` | 2자리 연도 (`26`, `27`, ...) | 대상 SonarQube Community Build 출시 연도 |
| 2 | `SQ_M` | 1~2자리 월 (`1`~`12`, 선행 `0` 없음) | 대상 SonarQube Community Build 월간 릴리즈 번호 |
| 3 | `FEATURE` | `0` 이상 정수 | 동일 SonarQube 버전대 내 기능 추가·기능 개선·구조 변경 순번 |
| 4 | `PATCH` | `0` 이상 정수 | 동일 SonarQube 버전대 내 보안 패치·버그 수정·번역/시드 보강 순번 |

> **선행 `0` 미사용 규칙**: `SQ_M`은 업스트림 SonarQube 공식 표기(`26.12`, `27.1`)와 1:1로 맞추기 위해 1~9월에도 선행 `0`을 붙이지 않습니다(예: `27.01.0.0`이 아니라 `27.1.0.0`).

## 증분 규칙

| 변경 유형 | 변경 대상 자리 | 하위 자리 처리 | 예시 |
| --- | --- | --- | --- |
| 신규 SonarQube 월간 버전 대응 | `SQ_YY.SQ_M` 갱신 | `FEATURE=0`, `PATCH=0` 초기화 | `26.11.3.4` → `26.12.0.0` |
| 동일 버전대 내 기능 추가·개선 | `FEATURE` `+1` | `PATCH=0` 초기화 | `26.12.0.2` → `26.12.1.0` |
| 동일 버전대 내 보안 패치·버그 수정·시드 보강 | `PATCH` `+1` | 유지 | `26.12.0.0` → `26.12.0.1` / `26.12.1.0` → `26.12.1.1` |

- 동일 `SQ_YY.SQ_M` 버전대 안에서는 운영 설정과 DB 스키마의 하위 호환성 유지를 원칙으로 합니다.
- 불가피하게 설정 키 변경이나 업그레이드 조치가 필요한 변경이 포함되면 `FEATURE` 자리를 올리고, 릴리즈 노트 최상단에 `업그레이드 안내 및 호환성 변경` 섹션을 명시합니다.

## 전체 릴리즈 라인 구분 및 정렬

- 모든 자리가 순수 숫자와 점(`.`)으로 구성되므로 Gradle, GitHub Releases, 보안 자문(GHSA) 버전 범위 표현에서 단조 증가 순서가 보장됩니다.
  - 정렬 예시: `26.11.0.0` < `26.11.3.0` < `26.11.3.4` < `26.12.0.0` < `26.12.0.1` < `26.12.1.0` < `27.1.0.0`
- 전체 릴리즈 라인 구분:
  - `v26.11.0.0`~`v26.11.2.0`: 구 SonarQube 언어 플러그인 병행 라인 (지원 종료)
  - `v26.11.3.0`~`v26.11.3.4`: 플러그인 비의존 리버스 프록시 전환 라인 (`26.11` 대상, 이전 월간 버전대)
  - `v26.12.0.0+`: SonarQube `26.12` 대상 활성 지원 라인

## 소급 전환 릴리즈의 소스·매니페스트 버전 경계

`v26.11.0.0`~`v26.11.3.4` 9개 릴리즈는 공개 Git 커밋 이력과 기빌드 배포 바이너리의 바이트 무결성을 그대로 보존(커밋 재작성·재빌드 미수행)하면서 Git 태그명, GitHub Release 자산 외부 파일명, `SHA256SUMS.txt` 항목명만 4자리 체계로 소급 전환된 릴리즈입니다. 이에 따라 해당 9개 태그 커밋의 `build.gradle.kts` `version`과 배포 JAR 내부 `META-INF/MANIFEST.MF`의 `Implementation-Version`은 당시 빌드 버전(`1.0.0`~`2.0.4`)을 유지하며, `v26.12.0.0`부터 Git 태그·소스 `version`·JAR 파일명·`MANIFEST.MF`(`Implementation-Version`)가 모두 동일하게 일치합니다.

| 공식 Git 태그 | 배포 JAR 외부 파일명 | 태그 커밋 `build.gradle.kts` `version` 및 JAR `Implementation-Version` | 비고 |
| --- | --- | --- | --- |
| `v26.11.0.0` | `sonarqube-ko-translator-26.11.0.0.jar` | `1.0.0` | 무재작성 소급 리태깅·파일명 전환 |
| `v26.11.1.0` | `sonarqube-ko-translator-26.11.1.0.jar` | `1.1.0` | 무재작성 소급 리태깅·파일명 전환 |
| `v26.11.1.1` | `sonarqube-ko-translator-26.11.1.1.jar` | `1.1.1` | 무재작성 소급 리태깅·파일명 전환 |
| `v26.11.2.0` | `sonarqube-ko-translator-26.11.2.0.jar` | `1.2.0` | 무재작성 소급 리태깅·파일명 전환 |
| `v26.11.3.0` | `sonarqube-ko-translator-26.11.3.0.jar` | `2.0.0` | 무재작성 소급 리태깅·파일명 전환 |
| `v26.11.3.1` | `sonarqube-ko-translator-26.11.3.1.jar` | `2.0.1` | 무재작성 소급 리태깅·파일명 전환 |
| `v26.11.3.2` | `sonarqube-ko-translator-26.11.3.2.jar` | `2.0.2` | 무재작성 소급 리태깅·파일명 전환 |
| `v26.11.3.3` | `sonarqube-ko-translator-26.11.3.3.jar` | `2.0.3` | 무재작성 소급 리태깅·파일명 전환 |
| `v26.11.3.4` | `sonarqube-ko-translator-26.11.3.4.jar` | `2.0.4` | 무재작성 소급 리태깅·파일명 전환 |
| `v26.12.0.0+` | `sonarqube-ko-translator-<SQ_YY>.<SQ_M>.<FEATURE>.<PATCH>.jar` | `<SQ_YY>.<SQ_M>.<FEATURE>.<PATCH>` | 소스·매니페스트·태그·파일명 완전 일치 |

## 보안 패치 및 지원 범위 연동

- 보안 패치와 번역 시드 보강은 활성 지원 대상 SonarQube 버전대의 최신 `FEATURE` 라인을 기준으로 `PATCH` 버전을 올려 배포합니다.
- 상세 지원 범위와 취약점 제보 절차는 [보안 정책](../../SECURITY.md)을 참고하세요.
