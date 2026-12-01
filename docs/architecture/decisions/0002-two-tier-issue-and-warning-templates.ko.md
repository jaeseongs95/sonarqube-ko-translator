# ADR-0002: 2계층 이슈·핫스팟·분석 경고 템플릿 및 공개 시드 격리

[English](0002-two-tier-issue-and-warning-templates.md) · [문서 목차](../../guide.ko.md) · [ADR 목록](README.ko.md)

- **상태**: Accepted
- **날짜**: 2026-11-30

## 배경

이슈 메시지, 보안 핫스팟 설명, 플로우 단계, Compute Engine 분석 경고는 동적 식별자(변수명, 클래스 경로, 파일 개수 등)를 포함하며 인라인 `<code>` 하이라이트를 위해 `messageFormattings` 문자 위치 인덱스에 의존합니다. 정확 일치 캐시만으로는 새로운 저장소의 메시지를 번역할 수 없으며, 관측된 `issue_msg_ko` 데이터를 그대로 공개 시드에 내보내면 개별 프로젝트 식별자가 노출될 위험이 있습니다.

## 검토한 대안

1. **정확 일치 조회(`issue_msg_ko`)만 사용** — 조회는 단순하지만 처음 스캔하는 프로젝트나 변수명이 다른 메시지에서 실패하며, 이식 가능한 공개 시드를 구성할 수 없습니다.
2. **2계층 번역(`issue_msg_ko` 정확 일치 + `issue_msg_template_ko` `$1..$N` 정규식 템플릿), 3계층 Fail-open 통과 및 `export-seed` 제외** — JDK 25 `java.lang.classfile`로 분석기·코어 JAR 바이트코드에서 매개변수화된 템플릿을 추출하고, 번역 문자열 기준으로 `messageFormattings` 오프셋을 재계산하며, `export-seed` 대상에서 `issue_msg_ko`를 제외합니다.

## 결정 결과

**대안 2(2계층 번역 및 공개 시드 격리)** 를 채택합니다. `$1..$N` 매개변수 템플릿으로 신규 저장소의 동적 메시지를 일관되게 한국어화하면서 공개 시드 팩에는 프로젝트 종속 문구가 포함되지 않도록 보장할 수 있습니다.

## 결과 및 영향

- **긍정적 영향**: 신규 프로젝트에서도 `issue_msg_template_ko.jsonl.gz`만으로 이슈 메시지, 실행 플로우, 핫스팟 및 CE/스캐너 경고를 인라인 코드 강조와 함께 즉시 한국어화합니다.
- **부정적 영향 / 트레이드오프**: 템플릿 번역 시 `$1..$N` 자리표시자 번호를 유지해야 하며, SonarQube 메이저 업그레이드 후 `sync --scope issue-templates` 및 `sync --scope warnings` 실행이 필요합니다.
