# 설정 레퍼런스

[문서 목차](../guide.md)

이 문서는 [`application.yml`](../../src/main/resources/application.yml), [`L10nAppProperties`](../../src/main/java/io/github/jaeseongs95/sonarkotranslator/config/L10nAppProperties.java), [`.env.example`](../../.env.example)에 정의된 모든 환경변수와 Spring Boot 속성의 단일 정본입니다.

## 환경변수 명세

| 환경변수 | Spring 속성 | 자료형 | 필수 | 기본값 | 적용 범위 | 설명 |
| --- | --- | --- | :---: | --- | --- | --- |
| `PROXY_HOST` | `server.address` | string | 아니오 | `127.0.0.1` | 런타임 | 리버스 프록시 바인딩 주소 |
| `PROXY_PORT` | `server.port` | integer | 아니오 | `9000` | 런타임 | HTTP 프록시 및 관리 엔드포인트 수신 포트 |
| `SONAR_L10N_UPSTREAM_URL` | `sonar.l10n.upstream-url` | string (URI) | 아니오 | `http://127.0.0.1:9001` | 런타임 | 업스트림 SonarQube 서버 기본 URL |
| `SPRING_DATASOURCE_URL` | `spring.datasource.url` | string (JDBC) | 아니오 | `jdbc:postgresql://127.0.0.1:5433/sonar_l10n_ko` | 런타임 + CLI | 로컬라이징 PostgreSQL DB JDBC URL |
| `SPRING_DATASOURCE_USERNAME` | `spring.datasource.username` | string | 아니오 | `sonar` | 런타임 + CLI | `sonar_l10n_ko` 데이터베이스 사용자명 |
| `SPRING_DATASOURCE_PASSWORD` | `spring.datasource.password` | string | 예 | *(빈 문자열)* | 런타임 + CLI | `sonar_l10n_ko` 데이터베이스 비밀번호 |
| `SPRING_SQL_INIT_MODE` | `spring.sql.init.mode` | string | 아니오 | `always` | 런타임 + CLI | 기동 시 `classpath:schema.sql` 자동 실행 여부 (`always` 또는 `never`) |
| `SONAR_L10N_RELOAD_INTERVAL_MS` | `sonar.l10n.reload-interval-ms` | long (ms) | 아니오 | `60000` | 런타임 | 주기적 `MAX(modi_dttm)` 캐시 변경 감지 간격 |
| `SONAR_L10N_MAX_TRANSFORM_BYTES` | `sonar.l10n.max-transform-bytes` | long (bytes) | 아니오 | `33554432` | 런타임 | 응답 변환을 위해 버퍼링하는 최대 JSON 본문 크기(초과 시 원문 스트림 통과) |
| `SONAR_L10N_API_URL` | `sonar.l10n.api-url` | string (URI) | 아니오 | `http://127.0.0.1:9001` | CLI `sync` | `sync` 시 SonarQube 버전·메타데이터 조회용 API URL(응답 본문 `32MiB` 상한 적용) |
| `SONAR_L10N_SONAR_DB_URL` | `sonar.l10n.sonar-db-url` | string (JDBC) | 아니오 | `jdbc:postgresql://127.0.0.1:5433/sonarqube` | CLI `sync` | SonarQube 코어 DB 읽기 전용 JDBC URL |
| `SONAR_L10N_SONAR_DB_USERNAME` | `sonar.l10n.sonar-db-username` | string | 아니오 | `${SPRING_DATASOURCE_USERNAME}` (`sonar`) | CLI `sync` | SonarQube DB 읽기 전용 사용자명 |
| `SONAR_L10N_SONAR_DB_PASSWORD` | `sonar.l10n.sonar-db-password` | string | 아니오 | `${SPRING_DATASOURCE_PASSWORD}` | CLI `sync` | SonarQube DB 읽기 전용 비밀번호 |
| `SONAR_L10N_CONTAINER` | `sonar.l10n.sonar-container` | string | 아니오 | `sonarqube` | CLI `sync` | 웹 JS 번들·분석기 JAR 추출 대상 컨테이너 이름(`^[A-Za-z0-9][A-Za-z0-9_.-]{0,127}$`) |
| `SONAR_L10N_WORK_DIR` | `sonar.l10n.work-dir` | string (path) | 아니오 | `/opt/sonarqube-l10n/work` | CLI `sync` | 컨테이너 파일 임시 추출 작업 디렉터리(UNC·예약 장치명·심볼릭 링크/재해석 지점 거부 및 `NOFOLLOW_LINKS` 정규 파일 검증 적용) |
| `SONAR_L10N_DOCKER_BIN` | `sonar.l10n.docker-bin` | string (path) | 아니오 | `/usr/bin/docker` | CLI `sync` | Docker CLI 실행 파일의 로컬 절대 경로(상대 경로·단순 명령 이름·UNC/디바이스 경로·Windows 예약 장치명 거부) |

## `application.yml` 기본 설정

아래 속성은 [`application.yml`](../../src/main/resources/application.yml)에 정의된 고정 기본값이며, 필요 시 표준 Spring Boot `--property=value` 인자나 `SPRING_*` 환경변수로 재정의할 수 있습니다.

| 속성 | 기본값 | 용도 |
| --- | --- | --- |
| `spring.application.name` | `sonarqube-ko-translator` | Spring 애플리케이션 이름 |
| `server.forward-headers-strategy` | `framework` | 리버스 프록시 전달 헤더 프레임워크 처리 활성화 |
| `spring.threads.virtual.enabled` | `true` | 게이트웨이 및 MVC 요청 처리를 위한 Java 25 가상 스레드 활성화 |
| `spring.datasource.driver-class-name` | `org.postgresql.Driver` | 런타임용 PostgreSQL JDBC 드라이버 |
| `spring.sql.init.schema-locations` | `classpath:schema.sql` | `SPRING_SQL_INIT_MODE=always` 시 적용되는 ANSI SQL 스키마 경로 |
| `spring.servlet.multipart.max-file-size` | `256MB` | 대용량 스캐너 분석 리포트(`/api/ce/submit`) 프록시 전달 허용 |
| `spring.servlet.multipart.max-request-size` | `256MB` | 멀티파트 요청 전체 크기 제한 |
| `spring.task.scheduling.pool.size` | `2` | 주기적 캐시 갱신 스케줄러 스레드 풀 크기 |
| `management.endpoints.web.exposure.include` | `health,info` | `/actuator/health` 및 `/actuator/info`만 노출 |
| `management.endpoint.health.show-details` | `never` | 헬스 응답에 내부 상세 정보 미노출 |
