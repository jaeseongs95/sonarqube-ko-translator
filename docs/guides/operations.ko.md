# 운영 가이드

[English](operations.md) · [문서 목차](../guide.ko.md)

이 가이드는 `sonarqube-ko-translator`를 `systemd` 서비스로 등록하고, Nginx TLS 프록시 뒤에 배치하며, 캐시를 수동 갱신하고, 데이터를 백업·복구하거나 장애에 대응하는 절차를 다룹니다. 설정 키와 CLI 전체 명세는 [설정 레퍼런스](../reference/configuration.ko.md)와 [CLI 레퍼런스](../reference/cli.ko.md)를 참고하세요.

## 사전 요구사항

- `/opt/sonarqube-l10n/sonarqube-ko-translator.jar` 배치 및 `chmod 600` 권한이 설정된 `/opt/sonarqube-l10n/.env`
- PostgreSQL `sonar_l10n_ko` 데이터베이스에 시드 적재 완료
- Linux 호스트의 `root` 또는 `sudo` 권한

## systemd 서비스 등록

1. 비특권 시스템 서비스 계정을 생성하고 설치·작업 디렉터리 소유권을 부여합니다.

```bash
sudo useradd --system --no-create-home --shell /usr/sbin/nologin sonarqube-l10n
sudo mkdir -p /opt/sonarqube-l10n/work
sudo chown -R sonarqube-l10n:sonarqube-l10n /opt/sonarqube-l10n
```

2. [`systemd/sonarqube-l10n-proxy.service`](../../systemd/sonarqube-l10n-proxy.service) 파일을 `/etc/systemd/system/`으로 복사합니다. 이 유닛은 `sonarqube-l10n` 계정 및 파일시스템·권한 샌드박싱 설정으로 실행됩니다.

```bash
sudo cp systemd/sonarqube-l10n-proxy.service /etc/systemd/system/sonarqube-l10n-proxy.service
```

3. `ExecStart`의 Java 25 바이너리 경로와 JVM 힙 옵션을 호스트 환경에 맞게 확인한 뒤 서비스를 활성화합니다.

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now sonarqube-l10n-proxy.service
```

4. 서비스 상태와 로그를 확인합니다.

```bash
sudo systemctl status sonarqube-l10n-proxy.service --no-pager
sudo journalctl -u sonarqube-l10n-proxy.service -n 50 --no-pager
```

## Nginx TLS 리버스 프록시 연동

외부 접속용 Nginx 가상 호스트에서 관리 엔드포인트(`/_l10n`, `/actuator` 및 하위 경로·루트 경로·매트릭스 파라미터 변형 포함)를 엣지에서 차단하고 SonarQube 트래픽만 `127.0.0.1:9000`으로 전달하도록 설정합니다. `Accept-Language` 헤더가 유지되어야 하며 대용량 분석 리포트 전송을 위해 `client_max_body_size`를 `application.yml`의 멀티파트 한도(`256MB`)와 맞춥니다.

```nginx
location ^~ /_l10n {
    return 403;
}

location ^~ /actuator {
    return 403;
}

location ~* ^/(_l10n|actuator)([/;]|$) {
    return 403;
}

location / {
    proxy_pass http://127.0.0.1:9000;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_set_header X-Forwarded-Proto $scheme;
    client_max_body_size 256m;
}
```

설정을 반영합니다.

```bash
sudo nginx -t && sudo systemctl reload nginx
```

## 인메모리 캐시 즉시 갱신

프록시는 `SONAR_L10N_RELOAD_INTERVAL_MS` 주기마다 `MAX(modi_dttm)` 변경을 감지해 캐시를 갱신합니다. 번역 데이터나 시드를 적재한 직후 즉시 반영하려면 호스트 루프백에서 아래 요청을 보냅니다.

```bash
curl -s -X POST http://127.0.0.1:9000/_l10n/reload
```

반환된 JSON에서 `"reloaded":true` 및 각 캐시 맵 건수(`ruleNames`, `ruleSections`, `dashboards`, `uiMessages`, `issueMessages`, `issueTemplates`)가 정상인지 확인합니다.

## 데이터베이스 백업 및 복구

UI·규칙·이슈 템플릿을 휴대 가능한 시드 아카이브로 내보낼 때는 `export-seed`를 실행합니다(인스턴스 고유 데이터인 `issue_msg_ko`는 공개 시드에서 제외됩니다).

```bash
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar export-seed --out-dir /opt/sonarqube-l10n/backup-seed
```

`issue_msg_ko`와 `l10n_sync_log`를 포함한 전체 데이터베이스를 백업할 때는 `pg_dump`를 사용합니다.

```bash
pg_dump -h 127.0.0.1 -p 5433 -U sonar -Fc sonar_l10n_ko > sonar_l10n_ko.dump
```

## 동작 검증

프록시 헬스체크와 규칙 API 한국어 응답을 확인합니다.

```bash
curl -sf http://127.0.0.1:9000/actuator/health
curl -sf -H "Accept-Language: ko-KR" "http://127.0.0.1:9000/api/rules/search?ps=1" | head -c 200
```

## 문제 해결

| 증상 | 원인 | 해결 방법 |
| --- | --- | --- |
| `POST /_l10n/reload` 또는 `/actuator/*` 호출 시 `403 Forbidden` | 직접 루프백 요청이 아니거나 프록시 전달 헤더가 포함됨 | 외부 도메인이 아닌 프록시 호스트 내부에서 전달 헤더 없이 `http://127.0.0.1:9000`으로 직접 호출합니다 |
| 캐시 갱신 후에도 브라우저에 영문 UI가 남음 | 브라우저가 이전 응답이나 `304` 캐시를 보관 중 | 브라우저 강력 새로고침(`Ctrl+Shift+R`) 후 `GET /api/l10n/index?locale=ko&ts=1` 응답이 HTTP `200`과 `"effectiveLocale":"ko"`를 반환하는지 확인합니다 |
| 이슈 작업량이 `5 min`·`10 min`으로 표시됨 | SonarQube 프론트엔드가 `issue.effort`를 영문 정규식(`/[a-zA-Z]+/g`)으로 직접 파싱하는 의도된 동작 | 정상 동작이며 `work_duration.*` UI 레이블만 한국어화됩니다 |
| CLI 또는 API 클라이언트가 영문 규칙 설명을 받음 | 요청에 `Accept-Language: ko*` 헤더가 없음 | 비한국어 자동화 도구를 위한 의도된 통과 동작이며, 한국어 응답이 필요하면 `Accept-Language: ko-KR` 헤더를 포함합니다 |
| 기동 로그에 `Initial l10n cache load failed` 경고 출력 | PostgreSQL 연결 실패 또는 `.env` 인증 오류 | `SPRING_DATASOURCE_*` 설정과 DB 기동 상태를 확인하세요. 주기적 재시도가 자동으로 캐시를 복구합니다 |
