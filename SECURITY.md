# 보안 정책 (Security Policy)

**보안 취약점은 절대 공개 GitHub Issue, Pull Request 또는 Discussion에 등록하지 마십시오.**

## 취약점 제보 방법

의심되는 보안 취약점은 반드시 GitHub **비공개 취약점 제보(Private Vulnerability Reporting, PVR)** 채널을 통해 전달해 주십시오.

1. 저장소의 **Security** 탭 → **Advisories** → **Report a vulnerability** (`https://github.com/jaeseongs95/sonarqube-ko-translator/security/advisories/new`)로 이동합니다.
2. 신속한 검토를 위해 아래 정보를 함께 기재해 주세요.
   - 영향받는 릴리즈 버전 및 실행 환경(운영체제, Java, PostgreSQL, SonarQube Community Build 버전)
   - 취약점 유형 및 예상 영향 범위
   - 최소 재현 절차 및(파악된 경우) 권장 완화 방안

## 지원 버전

보안 패치는 아래 표에 명시된 버전 라인에 대해서만 제공됩니다. 지원이 종료된 버전을 사용 중인 경우 [마이그레이션 가이드](docs/guides/migration.md)를 따라 최신 지원 버전으로 업그레이드하시기 바랍니다.

| 버전 | 보안 지원 여부 | 비고 |
| --- | :---: | --- |
| `26.12.*` (`>= 26.12.0.0`, 최신 대상 SonarQube 버전대) | 지원 | 활성 지원 라인; [버전 체계 레퍼런스](docs/reference/versioning.md)에 따라 `PATCH` 자리로 보안 패치 배포 |
| `26.11.3.*` (`26.11.3.0` ~ `26.11.3.4`) | 전환 대상 | 플러그인 비의존 이전 월간 버전대; 최신 `26.12.*` 릴리즈로 업그레이드 권장 |
| `26.11.0.*` ~ `26.11.2.*` (`< 26.11.3.0`) | 미지원 | 구 언어 플러그인 병행 라인 지원 종료; 플러그인 제거 후 최신 지원 버전으로 마이그레이션 필요 |

## 책임 있는 공개 (Coordinated Vulnerability Disclosure) 절차

1. **접수 확인**: 비공개 제보 접수 후 영업일 기준 5일 이내 확인 회신을 목표로 합니다.
2. **비공개 검증 및 패치**: 공개 전 비공개 공간에서 취약점을 재현·검증하고 수정 및 회귀 테스트를 마친 패치 릴리즈를 준비합니다.
3. **2계층 공개 안내**: 패치 릴리즈 및 검증된 배포 산출물을 발행한 뒤 업그레이드를 권장하는 고수준 릴리즈 노트를 게시하며(공격 청사진·PoC·취약 내부 세부 미기재), 필요한 경우 영향/패치 버전 범위·심각도·임시 완화책을 포함한 GitHub Security Advisory(GHSA)를 공개합니다(제보자가 원할 경우 크레딧 표기).

## 적용 범위 안내

- **적용 범위**: 리버스 프록시 라우팅 및 크기 제한 기반 JSON/HTML 응답 변환(`SONAR_L10N_MAX_TRANSFORM_BYTES`), `/_l10n/**`·`/actuator/**` 직접 루프백 접근 제어, CLI `sync`·`import`·`export` 처리, 공식 릴리즈 JAR 및 시드 아카이브 무결성(`SHA256SUMS.txt`)
- **적용 제외**: 지원 종료된 구 플러그인 병행 라인(`< 26.11.3.0`), 사용자가 임의로 수정한 빌드, 업스트림 SonarQube 서버 또는 서드파티 분석기 플러그인 자체 결함, 본 저장소 외부의 TLS 리버스 프록시 설정 오류
