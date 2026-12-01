# ADR-0001: 플러그인 비의존 리버스 프록시 로컬라이제이션

[English](0001-plugin-free-reverse-proxy.md) · [문서 목차](../../guide.ko.md) · [ADR 목록](README.ko.md)

- **상태**: Accepted
- **날짜**: 2026-11-30

## 배경

`v1.x`에서는 웹 UI와 설정 항목을 한국어화하기 위해 SonarQube의 `extensions/plugins/` 디렉터리에 별도 확장된 `sonar-l10n-ko-plugin` JAR을 빌드해 배치해야 했습니다. 이 방식은 배포가 SonarQube 플러그인 로더에 결합되고, MIT 라이선스 프록시와 별도의 플러그인 JAR 산출물을 유지해야 하며, UI 번역이 바뀔 때마다 SonarQube 컨테이너를 재시작해야 하는 제약을 만들었습니다.

SonarQube Community Build `26.11.0` 분석 결과, 웹 UI 번들 로더가 참조하는 서버 측 로케일 엔드포인트는 `/api/l10n/index` 하나이며 `effectiveLocale`이 `"ko"`일 때 응답의 `messages` 맵을 UI 번들에 우선 적용함을 확인했습니다.

## 검토한 대안

1. **확장된 SonarQube 플러그인 JAR 빌드·배포 유지** — SonarQube `DefaultI18n` 내부에서 동작하지만 플러그인 API, 서드파티 JAR 아티팩트 및 컨테이너 재시작에 결합됩니다.
2. **리버스 프록시에서 `/api/l10n/index?locale=ko*` 직접 가로채기 및 변환** — PostgreSQL과 `CacheSnapshot`에 적재된 자체 번역(`UI_CORE`, `UI_FRONTEND`, `SETTING`)을 프록시에서 직접 병합해 반환하고, 캐시 갱신 뒤 오래된 `304 Not Modified` 응답을 막기 위해 `ts` 파라미터와 조건부 요청 헤더를 제거하며, `?locale=en` 요청은 그대로 통과시킵니다.

## 결정 결과

**대안 2(리버스 프록시에서 `/api/l10n/index` 직접 변환)** 를 채택합니다. 플러그인 JAR 배포를 완전히 제거할 수 있고, SonarQube 재시작 없이 `POST /_l10n/reload`로 UI 번역을 실시간 갱신할 수 있으며, `?locale=en` 요청을 깔끔하게 격리할 수 있습니다.

## 결과 및 영향

- **긍정적 영향**: 별도 SonarQube 플러그인 없이 동작하며 MIT 라이선스 자체 UI·설정 번역을 무중단으로 갱신할 수 있습니다.
- **부정적 영향 / 트레이드오프**: `build-jar` 명령, 플러그인 JAR 빌더, `SONAR_L10N_*_JAR` 설정 키를 제거했으며, `v1.x` 운영자는 업그레이드 시 기존 `sonar-l10n-ko-plugin-*.jar` 파일을 삭제해야 합니다.
