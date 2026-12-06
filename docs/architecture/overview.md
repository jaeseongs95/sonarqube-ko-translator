# 아키텍처 및 신뢰 경계

[문서 목차](../guide.md)

이 문서는 `sonarqube-ko-translator`가 왜 오프라인 리버스 프록시 구조를 선택했는지, 각 번역 파이프라인이 어떻게 HTML과 코드 구조를 보존하는지, 그리고 어떤 신뢰 경계가 런타임 트래픽과 SonarQube 내부 자원을 격리하는지 설명합니다. 엔드포인트 명세와 DB 컬럼 정의는 [API 및 DB 스키마 레퍼런스](../reference/api-and-schema.md)를 참고하세요.

## 배경

SonarQube Community Build `26.12.0`은 프론트엔드 UI 번들 조회(`/api/l10n/index`)만 로케일을 인식하고, 코딩 규칙·이슈·보안 핫스팟·Compute Engine 분석 경고는 내부적으로 `Locale.ENGLISH`를 사용합니다. SonarQube 서버 JAR를 직접 패치하거나 언어 플러그인에 의존하면 업그레이드마다 호환성 부담이 발생합니다. `sonarqube-ko-translator`는 업스트림 컨테이너를 수정하지 않고 앞단에서 JSON 응답만 선택적으로 치환합니다.

## 구성 요소 개요

```mermaid
flowchart LR
    browser["브라우저 (locale=ko / Accept-Language: ko)"] --> gateway["GatewayRoutesConfig (127.0.0.1:9000)"]
    cliClient["API 클라이언트 / CLI (영문 원문 통과)"] --> gateway
    gateway --> indexTx["L10nIndexPayloadTransformer"]
    gateway --> apiTx["ApiPayloadTransformer 구현체"]
    gateway --> upstream["업스트림 SonarQube (127.0.0.1:9001)"]
    indexTx --> transformSvc["ResponseTransformService"]
    apiTx --> transformSvc
    transformSvc --> cache["L10nCacheService (AtomicReference 스냅샷)"]
    cache --> db["PostgreSQL (sonar_l10n_ko)"]
    admin["관리 엔드포인트 (POST /_l10n/reload)"] --> cache
```

## 요청 라우팅과 확장 지점

`GatewayRoutesConfig`는 로컬라이징 트래픽과 일반 API 트래픽을 라우트 단계에서 분리합니다.

1. **번들 오버레이 라우트 (`ko-l10n-index`)**: `GET /api/l10n/index` 중 쿼리 파라미터 `locale`이 `(?i)^ko([_-].*)?$`와 일치할 때만 동작합니다. 본문 재작성을 위해 `Accept-Encoding` 헤더를 제거하고, 프록시 캐시 갱신 이후 브라우저가 구버전 `304 Not Modified` 캐시를 받지 않도록 `ts` 파라미터를 제거합니다. `?locale=en` 요청은 이 라우트를 타지 않고 영문 원문을 그대로 받습니다.
2. **헤더 기반 변환 라우트 (`ko-l10n-transform`)**: 규칙·이슈·핫스팟·대시보드·CE 분석 경고 엔드포인트의 `GET` 요청 중 `Accept-Language`가 `(?i).*ko.*`와 일치할 때만 응답을 치환합니다. 자동화 스캐너나 영문 API 클라이언트는 원문 그대로 응답을 받습니다.
3. **Fail-open 파이프라인 (`ResponseTransformService`)**: `SONAR_L10N_MAX_TRANSFORM_BYTES`(기본값 `33554432`바이트) 상한 내의 JSON 본문을 등록된 `ApiPayloadTransformer` 전략 빈들을 순회해 변환합니다(개방-폐쇄 원칙). 비JSON 본문, 상한 초과 응답, 빈 스냅샷, 예외 발생 시 업스트림 원문을 그대로 반환합니다.

## 로컬라이징 파이프라인

### UI 및 설정 오버레이

`L10nIndexPayloadTransformer`는 업스트림 `/api/l10n/index` 응답의 `effectiveLocale`을 `"ko"`로 바꾸고 `CacheSnapshot.uiMessages()`(`UI_CORE`, `UI_FRONTEND`, `SETTING`)를 `messages` 맵에 덮어씁니다. 미등록 키가 있어도 업스트림 기본 번들 키가 그대로 유지됩니다.

### 규칙 HTML DOM 및 코드 주석 파이프라인

`HtmlRuleDomService`는 정규식 문자열 치환 대신 Jsoup 1.24.1 HTML5 DOM 트리를 순회합니다.

- 설명 본문 세그먼트를 `src_sha256` 단위로 추출·치환해 `<code>`, `<a>`, `<pre>` 태그 구조를 보존합니다.
- 21개 언어의 `<pre><code>` 코드 블록은 RSyntaxTextArea 4.0.2 어휘 분석기로 토큰을 분리해 코드 문법을 손상하지 않고 주석(`// Noncompliant`, `// Compliant` 등)만 번역합니다.

### 3계층 이슈·핫스팟·분석 경고 번역

`IssueMessageTranslator`는 세 단계 우선순위로 메시지를 번역합니다.

1. **1계층 (정밀 매칭)**: `(rule_key, src_text)`로 `issue_msg_ko`를 조회하고, 없으면 와일드카드 `('*', src_text)`를 확인합니다.
2. **2계층 (템플릿 매칭)**: `priority` 오름차순·`src_template` 길이 내림차순으로 정렬된 `issue_msg_template_ko` 정규식을 `(rule_key)` 및 `'*'` 순으로 매칭해 `$1..$N` 캡처 그룹을 치환합니다.
3. **3계층 (Fail-open 통과)**: 일치하는 항목이 없으면 영문 원문을 변경하지 않고 전달합니다.

1·2계층 모두 `IssueMessageTranslator.remapFormattings`가 한국어 어순 변화에 맞춰 `messageFormattings`와 `flows[].locations[].msgFormattings`의 문자 오프셋(`start`, `end`, `type`)을 재계산해 인라인 코드 하이라이트가 깨지지 않게 유지합니다.

## 원자적 인메모리 캐싱

`L10nCacheService`는 불변 레코드 `CacheSnapshot`을 `AtomicReference`에 보관합니다. 기동 시와 `SONAR_L10N_RELOAD_INTERVAL_MS` 주기마다 4개 테이블의 `MAX(modi_dttm)`을 `UNION ALL`로 조회해 변경이 없으면 재적재를 건너뛰고, 변경되거나 `POST /_l10n/reload`가 호출되면 새 불변 스냅샷을 원자적으로 교체합니다.

## 신뢰 경계

- **기본 루프백 바인딩**: 프록시는 기본으로 `127.0.0.1:9000`에 바인딩되며 외부 노출 시 앞단 TLS 역프록시가 인증서 종료를 담당합니다.
- **관리 및 Actuator 엔드포인트 격리**: `/_l10n/**`(`POST /_l10n/reload` 포함)와 `/actuator/**`는 Tomcat 밸브 및 서블릿 필터 계층에서 정규화된 경로 비교, 실제 소켓 원격 주소 검증, 프록시 전달 헤더 차단을 통해 비루프백·프록시 경유 요청에 `403 Forbidden`을 반환합니다.
- **응답 버퍼링 상한**: `GatewayRoutesConfig`는 `SONAR_L10N_MAX_TRANSFORM_BYTES`(기본값 `33554432`바이트) 상한 내에서만 JSON 본문을 인메모리 버퍼링하고, 초과 응답은 원문 스트림 그대로 통과시킵니다.
- **런타임 외부 통신 차단**: 번역 응답은 로컬 PostgreSQL과 인메모리 스냅샷만 사용하며 외부 번역 API를 호출하지 않습니다.
- **자격증명 및 데이터 격리**: DB 자격증명은 `chmod 600` `.env` 파일에 보관하고, 선택적 `sync`는 SonarQube DB를 읽기 전용으로만 조회하며, `export-seed`는 프로젝트 고유 문자열 노출을 막기 위해 `issue_msg_ko`를 공개 시드에서 제외합니다.

## 설계 트레이드오프

- **플러그인 대신 프록시 방식 채택**: 추가 JVM 프로세스 하나를 운영하는 대신 SonarQube 플러그인 ABI 종속성과 라이선스 결합을 제거했습니다.
- **`issue.effort` 의도적 원문 유지**: SonarQube 웹 UI가 `5 min`, `10 min` 같은 작업량을 `/[a-zA-Z]+/g` 정규식으로 직접 파싱하므로 단위 유실을 막기 위해 원문을 유지하고 `work_duration.*` UI 레이블만 한국어화합니다.
- **아키텍처 결정 기록**: [ADR 목차](decisions/README.md)에서 [ADR-0001](decisions/0001-plugin-free-reverse-proxy.md), [ADR-0002](decisions/0002-two-tier-issue-and-warning-templates.md), [ADR-0003](decisions/0003-strict-ansi-sql-and-proven-parsers.md), [ADR-0004](decisions/0004-sonarqube-aligned-release-versioning.md), [ADR-0005](decisions/0005-retroactive-retagging-manifest-boundary.md)의 상세 배경을 확인할 수 있습니다.
