# 활용 신청·API 키 (FR-06·FR-07 — 설계 결정만, 구현 전)

- 기준일: 2026-12-17 (main `4fc35e8`, 코드 없음. 결정사항만 기록)
- 이슈: [#6](https://github.com/yuseon7667/dataGate/issues/6) [FR-06], [#7](https://github.com/yuseon7667/dataGate/issues/7) [FR-07]
- 일정 (Notion ①): 12/19 신청·승인·반려 API, 키 발급 (FR-06, FR-07) / 12/20 키 만료·폐기, 만료 스케줄러, 동시 승인 낙관적 락 테스트, 회고
- 12/18은 일정이 비어 있다 (FR-03 격리 테스트를 12/17에 끝냄)

## 목표

다른 테넌트 회원이 PUBLISHED 데이터셋에 활용을 신청하고, 소유 테넌트 관리자가 승인하면 API 키를 발급한다.
완료 기준 (Notion ③):
- FR-06: 승인 시 키 발급, 중복 승인 차단(낙관적 락)
- FR-07: 해시만 저장, 원문은 발급 시 1회만 노출, 만료 키는 401

## 완료된 것

- (없음) 12/17 dataset 세션에서 설계 결정만 했다

## 남은 것

- [ ] 새 세션 첫 작업: 결정 ②의 필터 조건(`:tenantId in (owner_tenant_id, applicant_tenant_id)`)이 Hibernate 7.4에서 실제로 동작하는지 학습 테스트로 확인한 뒤 계획 확정
- [ ] PR 1 `FR-06 활용 신청·승인·반려`
  - Flyway `V5__create_api_application.sql` (`lock_version`, `owner_tenant_id`, `applicant_tenant_id`, `reject_reason` 포함)
  - `ApiApplication` 엔티티: REQUESTED → APPROVED/REJECTED 도메인 메서드, `@Version`, `@Filter`
  - 공개 카탈로그 조회 (결정 ①), 신청, 내 신청 목록, 받은 신청 목록, 승인, 반려 API
  - 테스트: 상태 전이 단위, 역할별 권한(MockMvc), 격리(제3 테넌트 404, DRAFT·DEPRECATED는 카탈로그에 안 보임), 재신청 규칙 표 전부, 자기 테넌트 신청 거부, 반려 사유 없으면 400, **동시 승인**(스레드 2개 + `CountDownLatch`, 하나만 성공·나머지 409), **동시 신청**(REQUESTED 1건만), 모두 `@Transactional` 없이
- [ ] PR 2 `FR-07 API 키 발급·만료·폐기`
  - Flyway `V6__create_api_key.sql`
  - 승인 시 키 발급: `SecureRandom` 원문 + 접두사, SHA-256 해시와 prefix만 저장, 원문은 발급 응답에서 1회만
  - `isUsable(now)` 판정, `Clock` 주입으로 만료 경계값(직전·정각·직후) 테스트. `Clock` 빈은 이미 있다 (`common/config/JwtConfig`)
  - `@Scheduled` 만료 스케줄러(ACTIVE → EXPIRED), 폐기 API
  - 원문이 `toString`·로그에 안 남는지 테스트
- [ ] "만료 키는 401" 확인은 12/21 `/open-api/**` 인증 필터 때. FR-07에서는 도메인·서비스 판정까지
- [ ] `tenant-isolation.md` "나중에 정할 것"의 FR-06 항목을 구현 후 완료로 갱신

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/17 | ① 공개 카탈로그: 다른 테넌트에는 `PUBLISHED` 데이터셋만 보인다. Dataset 필터를 끈 전용 쿼리로 만들고 우회 이유를 주석·PR에 적는다 | Dataset 필터 때문에 다른 테넌트 데이터셋을 찾을 수도 신청할 수도 없다. 우회 경로를 하나로 모아 격리 테스트로 지킨다 |
| 12/17 | ② `api_application`에 `owner_tenant_id`·`applicant_tenant_id`를 두고 필터 조건을 `:tenantId in (owner_tenant_id, applicant_tenant_id)`로 | 소유 테넌트(승인자)와 신청 테넌트(신청자) 양쪽이 봐야 한다. 서비스 쿼리마다 조건을 넣는 방식(필터 없음)은 빠뜨리면 바로 노출된다. 비정규화 컬럼 2개를 감수 |
| 12/17 | ③ 신청은 모든 역할(OWNER·ADMIN·VIEWER) 가능 | |
| 12/17 | ③ 승인·반려·키 폐기는 **데이터셋 소유 테넌트의 OWNER·ADMIN**. 신청자는 자기 키를 폐기할 수 없다 | 다른 API와 같은 `hasAnyRole('OWNER','ADMIN')` 구조. 키 관리는 데이터 제공자 책임 |
| 12/17 | ③ 키 유효기간 **30일** | |
| 12/17 | ③ 재신청 규칙 (같은 신청자·같은 데이터셋, "진행 중인 것"이 있으면 409, 없으면 새 신청 레코드. 기존 신청은 덮어쓰지 않음) — 아래 표 | ERD 정책(이력 보존, UNIQUE 없음)을 따르고 "별도 확정"으로 남은 대기·반려 재신청을 정함 |
| 12/17 | ③ 관리자가 폐기한 뒤에도 바로 재신청 가능 | 단순하게 간다. 악용이면 관리자가 반려한다. "차단 해제" 기능은 1개월 차 범위 밖 |
| 12/17 | ③ 동시 신청(버튼 두 번)으로 REQUESTED가 2건 생기는 것을 **막는다**. 방법은 신청 전에 데이터셋 행 `SELECT ... FOR UPDATE` 추천 (새 세션 계획 때 확정) | UNIQUE 제약이 없어 확인 후 저장 사이에 경쟁이 생긴다 |
| 12/17 | ③ **자기 테넌트 데이터셋에는 신청할 수 없다** (`owner_tenant_id = applicant_tenant_id`면 거부) | 자기 회사 데이터는 내부 API(목록·단건 조회)로 이미 볼 수 있다. 활용 신청은 다른 회사 데이터를 쓰기 위한 절차 |
| 12/17 | ③ **반려 사유를 저장한다**: `api_application.reject_reason`(TEXT, NULL) 컬럼 추가 (ERD에 없음). 반려 시 필수, 승인·대기 때는 NULL | 신청자가 무엇을 고쳐 재신청할지 알 수 있다. 이력 보존 정책상 반려된 신청 레코드에 사유가 남는다 |
| 12/17 | ④ `api_application`에 `lock_version`(`@Version`) 추가 (ERD에 없음) | FR-06 "중복 승인 차단(낙관적 락)". `api_key.application_id UNIQUE`가 DB 차원의 2차 방어 |
| 12/17 | PR을 2개로 나눈다: FR-06 → FR-07 | 한 번에 요구사항 하나 |

### 재신청 규칙

| 기존 상태 | 재신청 결과 |
| --- | --- |
| 신청 없음 | 201, 새 신청 |
| REQUESTED (심사 대기) | **409** |
| REJECTED | 201, 새 신청 |
| APPROVED + 키 사용 가능 (ACTIVE이고 만료 전) | **409** |
| APPROVED + 키 만료 (30일 지남) | 201, 새 신청. 만료는 상태값이 아니라 `expires_at`과 현재 시각으로 판단 (스케줄러 전이어도) |
| APPROVED + 키 폐기 | 201, 새 신청 |

### 아직 안 정한 것

- 자기 테넌트 신청 차단의 응답 코드: 400(요청 자체가 잘못) 추천, 새 세션 계획 때 확정
- 반려 사유 길이 제한 (예: 1~500자)

## 관련 파일 / 테이블

- Notion "ERD 자세한 사항" 3-6 ApiApplication, 3-7 ApiKey
- 아직 코드 없음. 예정 패키지 `com.datagate.application`, `com.datagate.apikey` (CLAUDE.md 패키지 구조)

## 주의사항

- `findById`를 쓰지 않는다. 필터가 안 걸린다 (`tenant-isolation.md`)
- API 키 원문은 저장·로그 금지. 발급 응답에서 1회만
- GitHub 이슈 #9·#10이 둘 다 `[FR-09] 사용량 제한`이다. FR-10(#11)과 별개로 중복 이슈로 보인다 — 정리할지 사용자 확인 필요
