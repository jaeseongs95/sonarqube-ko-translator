# Operations Guide

[한국어](operations.ko.md) · [Documentation Index](../guide.md)

This guide explains how to run `sonarqube-ko-translator` as a `systemd` service, terminate TLS in front of it with Nginx, reload the localization cache on demand, back up data, and diagnose runtime issues. For configuration keys and CLI options, see the [Configuration Reference](../reference/configuration.md) and [CLI Reference](../reference/cli.md).

## Prerequisites

- Deployed JAR at `/opt/sonarqube-l10n/sonarqube-ko-translator.jar` and `/opt/sonarqube-l10n/.env` with `chmod 600`
- Seed data imported into PostgreSQL `sonar_l10n_ko`
- Root or `sudo` access on the Linux host

## Register the systemd Service

1. Create the dedicated unprivileged service user and grant ownership of the installation and work directories:

```bash
sudo useradd --system --no-create-home --shell /usr/sbin/nologin sonarqube-l10n
sudo mkdir -p /opt/sonarqube-l10n/work
sudo chown -R sonarqube-l10n:sonarqube-l10n /opt/sonarqube-l10n
```

2. Copy [`systemd/sonarqube-l10n-proxy.service`](../../systemd/sonarqube-l10n-proxy.service) to `/etc/systemd/system/`. The unit runs as `sonarqube-l10n` with systemd filesystem and capability sandboxing enabled:

```bash
sudo cp systemd/sonarqube-l10n-proxy.service /etc/systemd/system/sonarqube-l10n-proxy.service
```

3. Verify that `ExecStart` points to your Java 25 binary and adjust memory flags if needed, then enable and start the service:

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now sonarqube-l10n-proxy.service
```

4. Check service status and logs:

```bash
sudo systemctl status sonarqube-l10n-proxy.service --no-pager
sudo journalctl -u sonarqube-l10n-proxy.service -n 50 --no-pager
```

## Front the Proxy with Nginx TLS

Configure your external virtual host to deny administrative endpoints (`/_l10n` and `/actuator`, including subpaths, root paths, and matrix-parameter variants) at the edge and forward SonarQube traffic to `127.0.0.1:9000` while preserving `Accept-Language` and supporting large analysis report uploads (`256MB` limit matches `application.yml`):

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

Reload Nginx after editing the site configuration:

```bash
sudo nginx -t && sudo systemctl reload nginx
```

## Refresh the In-Memory Cache on Demand

Scheduled reloads run every `SONAR_L10N_RELOAD_INTERVAL_MS` milliseconds when `MAX(modi_dttm)` changes. After importing translations or seeds manually, force an immediate reload from loopback:

```bash
curl -s -X POST http://127.0.0.1:9000/_l10n/reload
```

Verify that the JSON response returns `"reloaded":true` and expected non-zero map counts (`ruleNames`, `ruleSections`, `dashboards`, `uiMessages`, `issueMessages`, `issueTemplates`).

## Back Up and Restore Localization Data

To export portable translated records (UI, rules, and issue/warning templates, excluding instance-specific `issue_msg_ko`):

```bash
set -a && source /opt/sonarqube-l10n/.env && set +a
java -Xmx512m -jar /opt/sonarqube-l10n/sonarqube-ko-translator.jar export-seed --out-dir /opt/sonarqube-l10n/backup-seed
```

To back up all tables including instance-specific `issue_msg_ko` and `l10n_sync_log`:

```bash
pg_dump -h 127.0.0.1 -p 5433 -U sonar -Fc sonar_l10n_ko > sonar_l10n_ko.dump
```

## Verification

Confirm that the daemon is active, healthy, and returning Korean payloads:

```bash
curl -sf http://127.0.0.1:9000/actuator/health
curl -sf -H "Accept-Language: ko-KR" "http://127.0.0.1:9000/api/rules/search?ps=1" | head -c 200
```

## Troubleshooting

| Symptom | Cause | Resolution |
| --- | --- | --- |
| `403 Forbidden` from `POST /_l10n/reload` or `/actuator/*` | Request is not direct loopback or includes proxy forwarding headers | Call `http://127.0.0.1:9000` directly on the proxy host without forwarding headers |
| Browser continues showing stale English UI after cache reload | Browser cached `messages-*.js` or HTTP `304` before update | Hard-refresh browser (`Ctrl+Shift+R`) and verify `GET /api/l10n/index?locale=ko&ts=1` returns HTTP `200` with `"effectiveLocale":"ko"` |
| Issue effort stays `5 min` or `10 min` | Intentional behavior; SonarQube JS parses `issue.effort` via `/[a-zA-Z]+/g` | No action required; `work_duration.*` labels are localized instead |
| API client or CLI receives English rule descriptions | Request lacks `Accept-Language: ko*` header | Intended fail-open isolation for non-Korean automation clients; add `Accept-Language: ko-KR` to request Korean output |
| Startup log warns `Initial l10n cache load failed` | PostgreSQL is unreachable or credentials in `.env` are invalid | Verify `SPRING_DATASOURCE_*` settings and PostgreSQL availability; the scheduled reload retries automatically |
