# 시작하기

[English](getting-started.md) · [문서 목차](../guide.ko.md)

이 튜토리얼에서는 최신 릴리즈 아티팩트를 내려받아 사전 번역된 시드를 `sonar_l10n_ko` 데이터베이스에 적재하고, 리버스 프록시를 실행해 한국어 응답을 검증합니다.

## 사전 요구사항

- Java 25(Eclipse Temurin 25 LTS 권장)가 설치된 Linux, macOS 또는 Windows 호스트
- 데이터베이스를 생성할 수 있는 PostgreSQL 15 이상
- `http://127.0.0.1:9001`에서 실행 중이며 한국어 플러그인 JAR가 제거된 SonarQube Community Build `26.11.0`
- GitHub CLI(`gh`) 및 `curl`

## 1단계: 작업 디렉터리 생성 및 릴리즈 다운로드

`/opt/sonarqube-l10n` 디렉터리를 만들고 최신 릴리즈 파일과 체크섬을 내려받아 검증합니다.

```bash
sudo mkdir -p /opt/sonarqube-l10n/seed
cd /opt/sonarqube-l10n
gh release download --repo jaeseongs95/sonarqube-ko-translator --dir . --clobber
sha256sum -c SHA256SUMS.txt
cp sonarqube-ko-translator-*.jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar
mv *.jsonl.gz /opt/sonarqube-l10n/seed/
```

`sha256sum` 출력에서 모든 파일이 `OK`로 표시되어야 합니다.

## 2단계: 데이터베이스 및 환경변수 파일 생성

PostgreSQL에 `sonar_l10n_ko` 데이터베이스를 만들고 `/opt/sonarqube-l10n/.env` 파일을 생성합니다.

```bash
psql -U postgres -c "CREATE DATABASE sonar_l10n_ko;"
cat <<'EOF' > /opt/sonarqube-l10n/.env
SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5433/sonar_l10n_ko
SPRING_DATASOURCE_USERNAME=sonar
SPRING_DATASOURCE_PASSWORD=CHANGE_ME
PROXY_HOST=127.0.0.1
PROXY_PORT=9000
SONAR_L10N_UPSTREAM_URL=http://127.0.0.1:9001
EOF
chmod 600 /opt/sonarqube-l10n/.env
```

`CHANGE_ME`와 포트 `5433`은 환경에 맞는 PostgreSQL 접속 정보로 변경하세요.

## 3단계: 사전 번역 시드 적재

환경변수를 불러온 뒤 시드 적재 명령을 실행합니다. 시작 시 `schema.sql`이 테이블을 자동으로 생성합니다.

```bash
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar import-seed --seed-dir /opt/sonarqube-l10n/seed
```

기대 출력:

```text
IMPORTED_SEED ui=9392 rules=30840 issueTemplates=2935
```

## 4단계: 리버스 프록시 기동

CLI 서브커맨드 없이 애플리케이션을 실행합니다.

```bash
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx256m -Xms128m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar
```

정상 기동 로그에는 다음 캐시 적재 메시지가 출력됩니다.

```text
Loaded l10n cache: ruleNames=11895, ruleSections=18945, dashboards=17, uiMessages=9375, issueMessages=0, issueTemplateRules=1834
```

## 5단계: 헬스체크 및 한국어 응답 검증

새 터미널에서 헬스체크와 한국어·영문 번들 응답을 확인합니다.

```bash
curl -s http://127.0.0.1:9000/actuator/health
curl -s "http://127.0.0.1:9000/api/l10n/index?locale=ko" | head -c 120
curl -s -H "Accept-Language: ko-KR" "http://127.0.0.1:9000/api/l10n/index?locale=en" | head -c 120
```

확인 기준:

- `/actuator/health`가 `{"status":"UP"}`을 반환합니다.
- `?locale=ko` 요청은 `"effectiveLocale":"ko"`와 한국어 번들 메시지를 반환합니다.
- `?locale=en` 요청은 `Accept-Language: ko-KR` 헤더와 함께 보내도 `"effectiveLocale":"en"` 원문을 그대로 반환합니다.

## 다음 단계

- [운영 가이드](../guides/operations.ko.md)에서 `systemd` 등록과 Nginx TLS 연동 절차를 진행합니다.
- 모든 환경변수 명세는 [설정 레퍼런스](../reference/configuration.ko.md)에서 확인합니다.
- 요청 흐름과 설계 원리는 [아키텍처 및 신뢰 경계](../architecture/overview.ko.md)를 참고하세요.
