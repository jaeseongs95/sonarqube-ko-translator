# Security Policy

**English** | [한국어](SECURITY.ko.md)

**Please do not report security vulnerabilities through public GitHub issues, pull requests, or discussions.**

## Reporting a Vulnerability

Report suspected security vulnerabilities privately through GitHub **Private Vulnerability Reporting (PVR)**:

1. Open the repository's **Security** tab → **Advisories** → **Report a vulnerability** (`https://github.com/jaeseongs95/sonarqube-ko-translator/security/advisories/new`).
2. Provide as much relevant context as possible:
   - Affected release version(s) and runtime environment (OS, Java, PostgreSQL, and SonarQube Community Build version)
   - High-level description of the vulnerability class and potential impact
   - Minimal steps to reproduce and any suggested mitigation, if known

## Supported Versions

Security updates are provided for the release lines listed below. Operators running unsupported versions should upgrade using the [Migration Guide](docs/guides/migration.md).

| Version | Supported | Notes |
| --- | :---: | --- |
| `2.x` (`>= 2.0.0`) | Yes | Active plugin-free release line |
| `1.x` (`< 2.0.0`) | No | End of support; migrate to `2.x` |

## Coordinated Vulnerability Disclosure Process

1. **Acknowledgement**: Maintainers aim to acknowledge receipt of a private report within 5 business days.
2. **Private Investigation & Patch**: We validate the report privately, develop and verify a fix, and prepare a patched release before any public disclosure.
3. **Two-Tier Disclosure**: Once the patched version is published, we issue high-level release notes recommending upgrade (without exploit blueprints, PoCs, or internal vulnerability details) and, when applicable, publish a GitHub Security Advisory (GHSA) with SemVer affected and patched ranges, severity, and workarounds, crediting the reporter unless anonymity is requested.

## Scope Notes

- **In scope**: Reverse-proxy routing and bounded JSON/HTML payload transformation (`SONAR_L10N_MAX_TRANSFORM_BYTES`), direct-loopback access control on `/_l10n/**` and `/actuator/**`, CLI `sync` / `import` / `export` handling, and official release JAR and seed archive integrity (`SHA256SUMS.txt`).
- **Out of scope**: Unsupported `1.x` releases, user-modified builds, vulnerabilities originating inside upstream SonarQube or third-party analyzer plugins, and external TLS reverse-proxy misconfigurations outside this repository.
