# 활용 신청·API 키 (FR-06·FR-07 완료)

- 기준일: 2026-12-21 (main `585b70b`)
- 관련 PR
  - [#31](https://github.com/yuseon7667/dataGate/pull/31) FR-06 활용 신청·승인·반려 — 머지됨 (squash, 12/20)
  - [#33](https://github.com/yuseon7667/dataGate/pull/33) FR-06 승인 시 데이터셋 상태 확인·신청 사유 길이 제한 (패키지 이름 변경 포함) — 머지됨 (12/21)
  - [#35](https://github.com/yuseon7667/dataGate/pull/35) FR-07 API 키 발급 — 머지됨 (12/21)
  - [#37](https://github.com/yuseon7667/dataGate/pull/37) FR-07 API 키 폐기·만료 스케줄러 — 머지됨 (12/21)
- 이슈: [#6](https://github.com/yuseon7667/dataGate/issues/6) [FR-06] — **닫힘** (#35). [#7](https://github.com/yuseon7667/dataGate/issues/7) [FR-07] — **닫힘** (#37)
- 일정 (Notion ①): 12/19 신청·승인·반려 API, 키 발급 (FR-06, FR-07) / 12/20 키 만료·폐기, 만료 스케줄러, 동시 승인 낙관적 락 테스트, 회고
- 12/18은 일정이 비어 있다 (FR-03 격리 테스트를 12/17에 끝냄)

## 목표

다른 테넌트 회원이 PUBLISHED 데이터셋에 활용을 신청하고, 소유 테넌트 관리자가 승인하면 API 키를 발급한다.
완료 기준 (Notion ③):
- FR-06: 승인 시 키 발급, 중복 승인 차단(낙관적 락)
- FR-07: 해시만 저장, 원문은 발급 시 1회만 노출, 만료 키는 401

## 완료된 것

### FR-06 (PR #31, 12/20 머지)
- 학습 테스트 `ApiApplicationFilterLearningTest` (계획 확정 전에 먼저 실행)
  - L1: `:tenantId in (owner_tenant_id, applicant_tenant_id)`가 Hibernate 7.4에서 동작. 소유·신청 테넌트는 보고 제3 테넌트는 못 봄
  - L2: 같은 필터 이름(`tenantFilter`)에 엔티티별 조건을 달아도 각자 적용 → `TenantFilterJpaTransactionManager` 변경 없음
  - L3: JPQL로 Dataset을 join하면 **Dataset 필터가 join 대상에도 걸린다** → 신청 테넌트는 데이터셋 이름을 join으로 못 가져옴
- `V5__create_api_application.sql`: ERD + `owner_tenant_id`, `applicant_tenant_id`, `reject_reason`, `lock_version`. 인덱스 `(dataset_id, applicant_id)`, `(owner_tenant_id, status)`, `(applicant_tenant_id)`. UNIQUE 없음
- `ApiApplication`: `approve`/`reject` 도메인 메서드, `@Version`, 두 컬럼 `@Filter`. 데이터셋·회원·테넌트는 `@ManyToOne` 대신 ID(Long) 컬럼
- `PublishedDatasetQuery` (JdbcTemplate): **Dataset 필터를 우회하는 경로를 이 클래스 하나로 모음**. `findPublished`/`countPublished`(카탈로그), `lockPublished`(`SELECT ... FOR UPDATE`)
- `ApiApplicationService`(apply·approve·reject·listMine·listReceived), `CatalogService`
- API
  - `GET /api/catalog/datasets`: 전 역할, 다른 테넌트의 PUBLISHED만
  - `POST /api/catalog/datasets/{id}/applications`: 전 역할, 201
  - `GET /api/applications/mine`: 전 역할
  - `GET /api/applications/received`: OWNER·ADMIN
  - `POST /api/applications/{id}/approve`, `/reject`: 소유 테넌트의 OWNER·ADMIN
- 응답 코드
  - 신청: 없는·DRAFT·DEPRECATED 데이터셋 404(같은 본문), 자기 테넌트 400, 진행 중인 신청 있음 409 `APPLICATION_IN_PROGRESS`
  - 승인·반려: 제3 테넌트 404(없는 ID와 같은 본문), 신청 테넌트 403, 이미 처리됨 409 `INVALID_STATE`, 동시 승인 409 `CONFLICT`
  - 반려 사유가 없거나 공백이거나 500자 초과면 400
- 테스트 43개 (모두 `@Transactional` 없음)
  - `ApiApplicationTest` 19: 상태 전이 표, 반려 사유 경계 1·500·501자, 자기 테넌트 거부
  - `ApiApplicationIntegrationTest` 18 (MockMvc, 실제 토큰): 역할별 권한, 격리, 재신청 규칙, 카탈로그(카탈로그에 보여도 `/api/datasets/{id}`는 404)
  - `ApiApplicationConcurrencyTest` 3: `@Version` 충돌(CyclicBarrier로 결정적), 서비스 동시 승인 2스레드, 동시 신청 8스레드
  - 학습 3
- 결함 주입 (12/17~20)
  - `@Filter` 제거 → L1 실패
  - `FOR UPDATE` 제거 → 동시 신청 실패
  - `@Version` 제거(초기값 0) → 동시 승인 2개 실패
  - 소유 테넌트 확인 제거 → 자기 승인 차단 실패
  - **잠금 전에 일반 SELECT 추가 → 동시 신청 실패** (REPEATABLE READ 스냅샷 함정 실증)
- 전체 `./gradlew test` 355개 통과, JaCoCo 라인 97.4% (824/846)

### FR-06 후속 (PR #33, 12/21 머지)
- 패키지 `com.datagate.application` → **`com.datagate.apiapplication`** (`application.application` 겹침 해소). CLAUDE.md 패키지 구조도 갱신
- 승인할 때 데이터셋이 PUBLISHED가 아니면 409 `INVALID_STATE` (`ApiApplicationService.ensureDatasetPublished`). 반려는 허용
  - 승인자는 소유 테넌트라 `DatasetRepository.findVisibleById`(필터 적용)로 확인한다. 필터 우회 없음
  - 순서: 신청 찾기(404) → 소유 테넌트 확인(403) → 데이터셋 상태(409) → 도메인 `approve`(409)
- 신청 사유: 앞뒤 공백을 뺀 기준 1000자 이하, 넘으면 400 (`ApiApplication.REASON_MAX_LENGTH`)
- 테스트 +4: 사유 1000/1001자 경계(단위·통합), 폐기 후 승인 409·반려 200, 폐기됐어도 제3 테넌트 404·신청 테넌트 403
- 결함 주입: `ensureDatasetPublished` 호출 제거 → 폐기 후 승인 테스트 실패
- 전체 `./gradlew test` 359개 통과, JaCoCo 라인 97.4% (838/860)

### FR-07 PR A: API 키 발급 (PR #35, 12/21 머지)
- **신청자가 직접 발급** (결정 F 변경 → 결정 K): `POST /api/applications/{id}/api-key` → 201 `{ applicationId, apiKey, prefix, expiresAt }`
  - 원문은 이 응답에서 1회만. 승인은 상태 전이만 하고 키를 만들지 않는다
  - 제3 테넌트 404, 신청자 본인이 아니면 403(같은 테넌트 다른 회원·소유 테넌트), 승인 전·데이터셋 폐기 409 `INVALID_STATE`, 이미 발급 409 `API_KEY_ALREADY_ISSUED`, 동시 발급은 UNIQUE로 409 `DUPLICATE`
  - 역할 무관(신청과 같음). 발급 시에도 데이터셋 PUBLISHED 확인 (`PublishedDatasetQuery.isPublished`, 결정 L·M)
- `V6__create_api_key.sql`: ERD + `owner_tenant_id`·`applicant_tenant_id`(api_application과 같은 필터). UNIQUE `application_id`, `key_hash`
- `com.datagate.apikey`
  - `domain/ApiKey`(해시·prefix만, `isUsable(now)` = ACTIVE이고 `now < expiresAt`, 정각부터 만료), `ApiKeyStatus`
  - `domain/ApiKeyGenerator`: `dg_<식별 8자>_<SecureRandom 32바이트 Base64URL 43자>`, `hash()` = SHA-256 소문자 hex 64자 (FR-08 인증에서도 사용)
  - `application/ApiKeyService.issue`(saveAndFlush, 만료 = 발급 + 30일), `IssuedApiKey`(toString 마스킹)
  - `infra/ApiKeyRepository`: `existsByApplicationId`, `findByApplicationIdIn`
- 재신청 판단 `ApiApplicationRepository.countInProgress(datasetId, applicantId, now)`: REQUESTED, 또는 APPROVED이면서 "쓸 수 없는 키가 없음"(키 미발급 또는 사용 가능)
- 신청 목록 응답에 `apiKey` 요약(prefix·상태·만료, 원문 없음). 페이지 신청 ID를 IN으로 묶어 읽음 (쿼리 3개)
- 테스트 +24
  - 단위: 생성기 5, `ApiKey` 4(만료 경계), `IssuedApiKeyTest` 1(toString)
  - 통합 +9: 발급·권한·중복·폐기·목록에 원문 없음·재신청(사용 가능 409, 만료·REVOKED·EXPIRED 201)
  - `ApiKeyFilterAndReapplyQueryTest` 3: api_key 필터, `countInProgress` 만료 경계(정각 0건), 키 미발급 승인은 진행 중
  - 동시 발급 1, 목록 쿼리 수 1 (`ApiApplicationListQueryCountTest`)
- 결함 주입: `<=`→`<`, `ApiKey` `@Filter` 제거, 원문을 key_hash에 저장, UNIQUE(application_id) 제거(3/3 실패) → 모두 테스트가 잡음
- 전체 `./gradlew test` 383개 통과, JaCoCo 라인 97.2% (923/950)

### FR-07 PR B: API 키 폐기·만료 스케줄러 (PR #37, 12/21 머지)
- 폐기 API `POST /api/applications/{id}/api-key/revoke`: 소유 테넌트 OWNER·ADMIN만 (결정 ③, 신청자는 폐기 불가)
  - 200 + 신청·키 요약(REVOKED), `revoked_at` 기록. 제3 테넌트·키 미발급 404, 신청 테넌트 403, 이미 REVOKED·EXPIRED 409 `INVALID_STATE`
  - `ApiKey.revoke(now)`: ACTIVE에서만. 시각상 만료됐지만 아직 ACTIVE인 키도 폐기 허용 (결정 Q)
  - 순서는 승인과 같다: `getReviewable`(404·403) → `ApiKeyService.revoke`(404·409)
- 만료 스케줄러 `ApiKeyExpiryScheduler`: cron `datagate.api-key.expire-cron`(기본 `"0 0 * * * *"`, 1시간), 테스트 프로필은 `"-"`로 끔 (결정 R)
  - `ApiKeyRepository.expireOverdue(now)`: 벌크 UPDATE `ACTIVE and expires_at <= now` → EXPIRED. REVOKED는 그대로, 다시 돌려도 결과가 같다
  - `ApiKeyService.expireOverdue`는 TenantContext가 있으면 `IllegalStateException` (모든 테넌트 대상이라 필터가 꺼져 있어야 함)
  - `common/config/SchedulingConfig`(`@EnableScheduling`) 신규 — 공통 설정
- 테스트 +15
  - 단위 3 (`ApiKeyTest`)
  - 통합 6: 폐기 권한, 키 미발급, 두 번 폐기, 목록에 REVOKED, 폐기 후 재신청
  - `ApiKeyExpiryTest` 6: 정각 경계, REVOKED 유지, 여러 테넌트와 멱등, TenantContext 거부, 스케줄러 호출, cron 꺼짐
- 결함 주입: `revoke` ACTIVE 확인 제거(2 실패), 벌크 UPDATE `<=`→`<`(1 실패), 폐기 소유 테넌트 확인 제거(1 실패)
- 전체 `./gradlew test` 398개 통과, JaCoCo 라인 97.2% (948/975). cron이 실제 시각에 도는지는 확인하지 않음 (사용자 판단으로 생략)

## 남은 것

- [x] 학습 테스트로 결정 ② 필터 조건 확인 (L1~L3 통과)
- [x] PR 1 `FR-06 활용 신청·승인·반려` (#31 머지)
- [x] PR #31에서 확인 요청한 4개 결정·반영 (12/21, #33. 결정사항 G~J)
- [x] FR-07 PR A `FR-07 API 키 발급` (#35 머지, 이슈 #6 닫힘)
- [x] FR-07 PR B `FR-07 API 키 폐기·만료 스케줄러` (#37 머지, 이슈 #7 닫힘)
- [x] FR-08 Open API에 넘길 것: **만료·폐기 키는 401**. 키는 `ApiKeyGenerator.hash(원문)`으로 `key_hash`(UNIQUE)를 찾고 `ApiKey.isUsable(now)`로 판정한다 (상태가 아니라 시각 기준이라 스케줄러 전이어도 정확). 인증 필터에는 TenantContext가 없으니 해시로 찾는 쿼리를 새로 만들고 필터 우회 이유를 적는다 → FR-08 #39에서 반영. `openapi/infra/OpenApiKeyLookup`이 key_hash로 찾고 `isUsable(now)`로 판정 (12/21)
- [x] FR-08 Open API에 넘길 것: **호출할 때마다 데이터셋이 PUBLISHED인지 확인**한다. 승인 시 확인(결정 I)은 승인 직후의 폐기까지 막지 못한다 → FR-08 #39·#41에서 반영. 메타·행 조회 모두 `OpenApiDatasetQuery.findPublished`로 확인, 아니면 404 (12/21)
- [x] `tenant-isolation.md` "나중에 정할 것"의 FR-06 항목을 완료로 갱신 (12/20)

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
| 12/17 | A. 자기 테넌트 데이터셋 신청은 **400** (`IllegalArgumentException` → `INVALID_INPUT`) | 상태 문제가 아니라 요청 자체가 잘못됨 |
| 12/17 | B. FR-06에서는 APPROVED를 일괄 "진행 중"(409)으로 본다. 키 만료·폐기 뒤 재신청은 FR-07에서 | api_key 테이블이 아직 없어 키 상태로 판단할 수 없다 |
| 12/17 | C. 신청 응답에 데이터셋 이름을 넣지 않고 `datasetId`만 | Dataset 필터가 join에도 걸린다 (L3). 이름을 넣으려면 우회 쿼리가 하나 더 필요 |
| 12/17 | D. 카탈로그·행 잠금 쿼리는 apiapplication 패키지의 `PublishedDatasetQuery`(JdbcTemplate)에 둔다 | dataset 기능 코드를 바꾸지 않는다. 필터 우회 경로를 한 클래스로 모은다 |
| 12/17 | E. 반려 사유는 앞뒤 공백을 뺀 기준 **1~500자** | |
| 12/17 | ~~F. 키 발급은 FR-07에서 `approve` 트랜잭션에 붙인다~~ → 12/21 결정 K로 바꿈 | PR 분리 |
| 12/17 | 동시 신청 방어는 데이터셋 행 `SELECT ... FOR UPDATE`, **트랜잭션의 첫 쿼리로** | MySQL REPEATABLE READ에서 일반 SELECT는 트랜잭션의 첫 일반 읽기 시점 스냅샷을 본다. 잠금 전에 일반 읽기가 있으면 잠금을 기다린 뒤에도 앞 요청의 신청을 못 보고 중복 저장한다 (결함 주입으로 확인) |
| 12/17 | 신청 테넌트가 승인·반려하면 403, 제3 테넌트는 404 | 신청 테넌트는 이 신청을 이미 볼 수 있어 존재를 숨길 이유가 없다. 제3 테넌트에는 존재를 숨긴다 |
| 12/17 | `ApiApplication`은 데이터셋·회원·테넌트를 `@ManyToOne` 대신 ID로 든다 | LAZY 로딩은 필터가 안 걸려 다른 테넌트 엔티티를 끌어올 여지가 생긴다. 다른 테넌트 엔티티를 읽을 일도 없다 |
| 12/21 | G. 카탈로그에서 자기 테넌트 데이터셋은 뺀다 | 카탈로그는 신청할 대상을 찾는 화면이고, 자기 데이터셋은 신청할 수 없다(400). 자기 데이터는 `/api/datasets`로 본다 |
| 12/21 | H. 패키지 이름 `com.datagate.apiapplication` | 도메인 이름 `application`이 계층 이름과 겹쳐 `application.application`이 됐다. FR-07의 `apikey`가 참조하기 전에 바꿈 |
| 12/21 | I. 승인할 때 데이터셋이 PUBLISHED가 아니면 409. 반려는 허용. 폐기 시 대기 신청을 자동 반려하지는 않는다 | 폐기된 데이터셋에 키가 발급되는 것을 막는다. 자동 반려는 dataset 코드(`deprecate`)를 바꿔야 하고 기능 사이 결합이 생긴다 |
| 12/21 | J. 신청 사유는 앞뒤 공백을 뺀 기준 1000자 이하 (선택) | 제한이 없으면 목록 응답(최대 100건)이 커진다. 활용 목적 설명이라 반려 사유(500)보다 길게 |
| 12/21 | K. **키는 승인 뒤 신청자 본인이 직접 발급받는다** (`POST /api/applications/{id}/api-key`). 승인은 상태 전이만 한다. 완료 기준 "승인 시 키 발급"은 "승인돼야만 발급"으로 충족 | 승인 트랜잭션에서 발급하면 원문이 승인자(데이터 제공사)에게 간다. 원문은 저장하지 않아 신청자에게 다시 보여줄 수 없고, 시스템 밖 전달이 생긴다 |
| 12/21 | L. 키 발급은 역할 무관, 신청자 본인만 (같은 테넌트 다른 회원·소유 테넌트 403) | 신청을 모든 역할이 할 수 있으므로 같은 기준. 키를 쓰는 사람만 원문을 본다 |
| 12/21 | M. 발급할 때도 데이터셋이 PUBLISHED인지 확인 (`PublishedDatasetQuery.isPublished`, 필터 우회 경로는 기존 클래스 하나 유지) | 결정 I(폐기된 데이터셋에 키를 주지 않음)를 발급 단계에도 적용. 신청자에게는 소유 테넌트 Dataset이 필터로 안 보인다 |
| 12/21 | N. `api_key`에 `owner_tenant_id`·`applicant_tenant_id` 비정규화, api_application과 같은 필터 | 결정 ②와 같은 방식. 인덱스를 타고 학습 테스트로 검증된 조건. FR-08 인증은 TenantContext 없이 `key_hash`로 찾아 영향 없음 |
| 12/21 | O. 키 형식 `dg_<식별 8자>_<비밀 43자>`, SHA-256 hex 저장 (bcrypt 아님) | 긴 난수라 사전 대입이 무의미. 같은 키면 같은 해시여야 `key_hash` UNIQUE로 바로 찾는다(FR-08) |
| 12/21 | P. FR-07을 PR A(발급) → PR B(폐기·만료 스케줄러)로 나눈다 | 한 번에 작게 |
| 12/21 | Q. 폐기는 소유 테넌트 OWNER·ADMIN만, ACTIVE에서만. 시각상 만료된 ACTIVE 키도 폐기 허용 | 결과가 같은 "쓸 수 없음"이라 해가 없고, 관리자에게 이유를 알기 어려운 409를 주지 않는다 |
| 12/21 | R. 만료 스케줄러는 1시간 주기 벌크 UPDATE, 중복 실행 방지(ShedLock 등) 없음, 테스트는 cron `"-"` | 사용 가능 판단은 `expires_at`이라 스케줄러는 상태 표시용. 같은 UPDATE는 여러 번 해도 결과가 같다 |
| 12/21 | S. 폐기와 만료가 동시에 닿아도 `@Version`을 두지 않는다 | REVOKED·EXPIRED 둘 다 쓸 수 없는 키이고 재신청 판단도 같다. ERD에 없는 컬럼이 늘어난다 |

### 재신청 규칙

| 기존 상태 | 재신청 결과 | 구현 |
| --- | --- | --- |
| 신청 없음 | 201, 새 신청 | FR-06 ✅ |
| REQUESTED (심사 대기) | **409** | FR-06 ✅ |
| REJECTED | 201, 새 신청 | FR-06 ✅ |
| APPROVED + 키 아직 안 받음 | **409** (발급받으면 된다) | FR-07 A ✅ |
| APPROVED + 키 사용 가능 (ACTIVE이고 만료 전) | **409** | FR-07 A ✅ |
| APPROVED + 키 만료 (30일 지남) | 201, 새 신청. 만료는 상태값이 아니라 `expires_at`과 현재 시각으로 판단 (스케줄러 전이어도) | FR-07 A ✅ |
| APPROVED + 키 폐기(REVOKED)·EXPIRED | 201, 새 신청 | FR-07 A ✅, 폐기 API 경로 B ✅ |

### 아직 안 정한 것

- 없음 (FR-07 계획 때 새로 생기면 추가)

## 관련 파일 / 테이블

- Notion "ERD 자세한 사항" 3-6 ApiApplication, 3-7 ApiKey
- 테이블: `api_application` (V5), `api_key` (V6)
- `src/main/java/com/datagate/apiapplication/`
  - `domain/ApiApplication`, `domain/ApplicationStatus`
  - `infra/ApiApplicationRepository`, `infra/PublishedDatasetQuery`
  - `application/ApiApplicationService`, `application/CatalogService`, `application/PageRanges`
  - `api/CatalogController`, `api/ApiApplicationController`, `api/MemberIds`, `api/dto/*`
- 테스트 `src/test/java/com/datagate/apiapplication/`
  - `domain/ApiApplicationTest`, `infra/ApiApplicationFilterLearningTest`
  - `api/ApiApplicationIntegrationTest`, `application/ApiApplicationConcurrencyTest`
- 다른 기능 코드: `ApiApplicationService`가 `dataset.infra.DatasetRepository`를 읽기만 한다 (결정 I). 공통 설정은 FR-07 PR B에서 `common/config/SchedulingConfig`만 추가했다
- `src/main/java/com/datagate/apikey/` (FR-07)
  - `domain/ApiKey`, `domain/ApiKeyStatus`, `domain/ApiKeyGenerator`
  - `application/ApiKeyService`(issue·revoke·expireOverdue), `application/ApiKeyExpiryScheduler`, `application/IssuedApiKey`, `infra/ApiKeyRepository`
  - 공통 설정: `common/config/SchedulingConfig`, `application.yml`·`application-test.yml`의 `datagate.api-key.expire-cron`
  - apiapplication 쪽: `application/ApplicationView`, `api/dto/IssuedApiKeyResponse`
  - 의존 방향은 apiapplication → apikey (apikey는 신청을 ID로만 안다)
- 테스트: `apikey/domain/ApiKeyGeneratorTest`, `ApiKeyTest`, `apikey/application/IssuedApiKeyTest`, `apikey/application/ApiKeyExpiryTest`,
  `apiapplication/infra/ApiKeyFilterAndReapplyQueryTest`, `apiapplication/application/ApiApplicationListQueryCountTest`

## 주의사항

- `findById`를 쓰지 않는다. 필터가 안 걸린다 (`tenant-isolation.md`). 신청 단건은 `ApiApplicationRepository.findVisibleById`
- 다른 테넌트 Dataset을 읽어야 하면 `PublishedDatasetQuery`에만 추가한다. 모든 쿼리에 `status = 'PUBLISHED'`를 건다
- `ApiApplicationService.apply`에서 `lockPublished`보다 먼저 DB를 읽는 코드를 넣지 않는다 (스냅샷 함정)
- 승인 동시성 테스트는 낙관적 락(`OptimisticLockingFailureException`)과 상태 검사(`InvalidStateException`) 둘 다 409로 허용한다. 순서에 따라 어느 쪽이든 나올 수 있다
- API 키 원문은 저장·로그 금지. 발급 응답에서 1회만. 원문을 담는 타입(`GeneratedApiKey`, `IssuedApiKey`, `IssuedApiKeyResponse`)은 `toString`에서 가린다. 새로 만들 때도 같게
- 재신청 판단(`countInProgress`)과 `ApiKey.isUsable`의 만료 기준(정각부터 만료)을 바꿀 때는 둘을 같이 바꾼다
- MySQL `DATETIME`은 초 단위로 반올림된다. 시각 경계 테스트는 엔티티 값이 아니라 DB에 저장된 값을 기준으로 잡는다
- 만료 처리(`ApiKeyService.expireOverdue`)는 TenantContext 없이 부른다. 요청 처리 중(TenantContext 있음)에 부르면 거부된다
- GitHub 이슈 #9·#10이 둘 다 `[FR-09] 사용량 제한`이다. FR-10(#11)과 별개로 중복 이슈로 보인다 — 정리할지 사용자 확인 필요
