# 마이그레이션 가이드 (플러그인 병행 라인 → 플러그인 비의존 라인)

[문서 목차](../guide.md)

이 가이드는 SonarQube 내부에 `sonar-l10n-ko-plugin-*.jar`를 설치해 사용하던 구 플러그인 병행 라인(`v26.11.0.0`~`v26.11.2.0`) 배포 환경을 플러그인 비의존 구조(`v26.11.3.0+` / `v26.12.0.0+`) 리버스 프록시로 전환하는 절차를 설명합니다. 환경변수 기본값과 CLI 명세는 [설정 레퍼런스](../reference/configuration.md)와 [CLI 레퍼런스](../reference/cli.md)를 참고하세요.

## 사전 요구사항

- `/opt/sonarqube-l10n/.env`와 PostgreSQL `sonar_l10n_ko`가 구성된 기존 플러그인 병행 운영 환경
- SonarQube 컨테이너 내부 플러그인 JAR 삭제 및 컨테이너 재시작 권한
- 체크섬 검증을 마친 최신 플러그인 비의존 릴리즈(`v26.11.3.0+` / `v26.12.0.0+`) JAR 및 시드(`.jsonl.gz`) 파일

## 마이그레이션 절차

1. 작업 전 기존 데이터베이스와 `.env` 파일을 백업합니다.

```bash
cp /opt/sonarqube-l10n/.env /opt/sonarqube-l10n/.env.bak
pg_dump -h 127.0.0.1 -p 5433 -U sonar -Fc sonar_l10n_ko > sonar_l10n_ko_pre_v2.dump
```

2. SonarQube 컨테이너의 `extensions/plugins/`에서 한국어 플러그인 JAR를 제거하고 컨테이너를 재시작합니다.

```bash
docker exec -u 0 sonarqube rm -f /opt/sonarqube/extensions/plugins/sonar-l10n-ko-plugin-*.jar
docker restart sonarqube
```

3. `/opt/sonarqube-l10n/.env`에서 더 이상 사용하지 않는 구 플러그인 환경변수(`SONAR_L10N_ORIG_JAR`, `SONAR_L10N_TARGET_JAR`)를 삭제하고, 제거된 `build-jar` 명령을 호출하는 스크립트를 정리합니다.

4. 새 버전의 JAR를 배치하고 확장된 `UI_CORE` 번들이 포함된 시드를 `ui_l10n_ko`에 적재합니다.

```bash
cp sonarqube-ko-translator-*.jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar import-seed --seed-dir /opt/sonarqube-l10n/seed
```

5. 리버스 프록시 서비스를 재시작하고 캐시 상태를 확인합니다.

```bash
sudo systemctl restart sonarqube-l10n-proxy.service
curl -s -X POST http://127.0.0.1:9000/_l10n/reload
```

## 결과 검증

1. SonarQube 컨테이너 플러그인 디렉터리에 한국어 플러그인 JAR가 남아 있지 않은지 확인합니다.

```bash
docker exec sonarqube ls -la /opt/sonarqube/extensions/plugins/
```

2. 프록시의 한국어 번들 치환, `ts` 캐시 파라미터 제거, `?locale=en` 원문 유지를 확인합니다.

```bash
curl -s "http://127.0.0.1:9000/api/l10n/index?locale=ko&ts=1" | head -c 120
curl -s -H "Accept-Language: ko-KR" "http://127.0.0.1:9000/api/l10n/index?locale=en" | head -c 120
```

`?locale=ko&ts=1` 요청은 HTTP `200`과 `"effectiveLocale":"ko"`를 반환해야 하며, `?locale=en` 요청은 `"effectiveLocale":"en"`을 유지해야 합니다. 또한 `/_l10n/reload` 응답의 `uiMessages` 값이 `9000`을 초과하는지 확인하세요.

## 문제 해결

| 증상 | 원인 | 해결 방법 |
| --- | --- | --- |
| 플러그인 제거 후 SonarQube 상태 확인 실패 | SonarQube 재기동 완료 전(약 60초 소요) | `GET http://127.0.0.1:9001/api/system/status`가 `"status":"UP"`을 반환할 때까지 대기합니다 |
| `Unknown command: build-jar` 오류 또는 구버전 UI 잔존 | 기존 배포 스크립트의 `build-jar` 호출 또는 브라우저 캐시 | 배포·크론 스크립트에서 `build-jar` 호출을 제거하고 브라우저 강력 새로고침을 수행합니다 |
| `/api/l10n/index?locale=ko`가 `"effectiveLocale":"en"`을 반환함 | `ui_l10n_ko` 시드가 아직 적재되지 않음 | `import-seed --seed-dir /opt/sonarqube-l10n/seed` 실행 후 `POST /_l10n/reload`를 호출합니다 |
