# 테넌트 데이터 격리 (FR-03 완료)

- 기준일: 2026-12-17 (main `9d56019`)
- 관련 PR: [#22](https://github.com/yuseon7667/dataGate/pull/22) FR-03 테넌트 필터로 데이터 격리 — 머지됨 (squash, 12/17)
- 이슈: [#3](https://github.com/yuseon7667/dataGate/issues/3) [FR-03] — **완료로 닫힘**
- 일정 (Notion ①): 12/17 TenantContext + Hibernate Filter, 12/18 다른 테넌트 데이터 접근 차단 통합 테스트 → **둘 다 12/17에 구현·테스트 통과**

## 목표

테넌트 소유 엔티티 조회에 Hibernate Filter(`tenant_id = :tenantId`)를 자동으로 걸어 다른 테넌트 데이터가 보이지 않게 한다.
완료 기준 (Notion ③): **다른 테넌트 데이터 조회 시 404, 통합 테스트 통과**.

## 완료된 것

### 구조 (`com.datagate.common.tenant`)
- `TenantContext`: ThreadLocal. `current()`, `require()`(비면 `IllegalStateException`), `runAs`/`callAs`(끝나면 이전 값 복원). `set`/`clear`는 패키지 전용
- `TenantContextFilter`: Security 체인에서 `BearerTokenAuthenticationFilter` 바로 뒤 (`SecurityConfig.addFilterAfter`). JWT `tenantId` 클레임으로 채우고 `finally`에서 비움
  - 인증 안 된 요청(가입·로그인)은 빈 채로 통과. JWT 인증인데 `tenantId` 클레임이 없으면 401 `AUTHENTICATION_FAILED`
  - `@Component`가 아니다 (Boot가 서블릿 필터로 한 번 더 등록하는 것을 막음)
- `package-info.java`의 `@FilterDef(name = "tenantFilter", @ParamDef(tenantId, Long))`, `TenantFilters`(이름·파라미터·조건 상수)
- `TenantFilterJpaTransactionManager` + `TenantFilterConfig`: Boot 기본 `transactionManager`를 대체. TenantContext가 있으면 필터를 켜고 없으면 끈다
  - `doBegin` 직후 (새 트랜잭션)
  - `doGetTransaction` (참여하는 트랜잭션 포함, 매 `getTransaction`마다). 테스트 `@Transactional`처럼 TenantContext가 정해지기 전에 시작된 트랜잭션에 서비스가 참여하는 경우
  - Boot 4.2 `JpaBaseConfiguration.transactionManager`가 `@ConditionalOnMissingBean(TransactionManager.class)`인 것을 jar에서 확인. 자동 설정과 같게 `TransactionManagerCustomizers`를 적용

### 엔티티·조회
- `@Filter`: `Dataset`, `Member`
- `DatasetRepository.findVisibleById` (JPQL `select d from Dataset d where d.id = :id`): `findByIdAndTenantId`를 대체
- `DatasetService.getOwned(datasetId)`: `TenantContext.require()` → `findVisibleById` → 없으면 404 `NOT_FOUND`. 업로드 서비스도 이것을 씀 (404 생성이 한 곳)
- `publish`/`deprecate`/`upload`에서 `tenantId` 인자를 없앴다 (`create`는 새 데이터셋의 테넌트가 필요해 유지)
- `DatasetRepository`, `MemberRepository`에 타입 레벨 `@Transactional(readOnly = true)` (아래 주의사항 참고)

### 테스트 (모두 `common/tenant/`)
- `TenantContextTest` 6: 기본 비어 있음·require 실패, callAs 뒤 비움, 예외에도 비움, 중첩 복원, null 거부, 자식 스레드에 전달 안 됨
- `TenantContextFilterTest` 6: JWT로 채우고 비움, 체인 예외에도 비움, 비인증 통과, JWT 아닌 인증, 클레임 없음 401, 요청 간 누수 없음
- `TenantFilterTest` 7 (Testcontainers, @Transactional 없음)
  - 트랜잭션 매니저 교체 확인
  - A 컨텍스트에서 findAll·count·findVisibleById·파생 쿼리·Member 조회가 A만 봄
  - 컨텍스트 없으면 필터 꺼짐
  - REQUIRES_NEW, 바깥 트랜잭션 참여
  - **학습:** `findById`(B 보임), 네이티브 쿼리·JdbcTemplate(필터 안 걸림)
- `TenantIsolationIntegrationTest` 10 (MockMvc, 실제 토큰, @Transactional 없음)
  - A OWNER → B 데이터셋 upload/publish/deprecate 404, **없는 ID와 응답 본문이 같음**
  - 거부 뒤 B 데이터 그대로: status, dataset_version, lock_version, row_count, 컬럼 수, data_row 수
  - 대조군: B는 자기 데이터셋 공개 200
  - A VIEWER 403
  - 같은 이메일이 두 테넌트에 있어도 로그인하면 각자 자기 테넌트 토큰을 받음
  - B에 있는 이메일도 A에 회원 추가 가능
  - tenantId 클레임 없는 토큰 401
  - 요청 후 TenantContext가 비어 있음
- 기존 `DatasetUploadServiceTest`: TenantContext를 채워 호출하도록 수정. +1 (TenantContext 없으면 `IllegalStateException`, 저장 없음)
- 결함 주입 (12/17): `syncTenantFilter`에서 `enableFilter`를 지우면 **10개 실패**
  - `TenantIsolationIntegrationTest` 4, `TenantFilterTest` 3
  - 기존 `DatasetControllerTest` 2, `DatasetUploadServiceTest` 1
- 전체 `./gradlew test` 270개 통과, JaCoCo 라인 96.8% (637/658)

## 남은 것

- [x] PR #22 머지 (12/17, `9d56019`), 이슈 #3 닫힘
- [x] `applyToLoadByKey` 적용 여부 결정 → false 유지 (12/17, 결정사항)
- [x] 다른 기능 handoff 반영 (12/17): `project-setup.md`(트랜잭션 매니저 교체, SecurityConfig 필터), `auth.md`(로그인과 필터), `dataset.md`, `member-roles.md`
- [x] CLAUDE.md "테넌트 격리" 규칙에 필터가 안 걸리는 경로와 새 엔티티 규칙 추가 (12/17 승인·반영)
- [ ] 나중에 정할 것
  - [x] FR-06 `api_application`: 두 테넌트 컬럼 필터 `:tenantId in (owner_tenant_id, applicant_tenant_id)`로 구현 (#31, 12/20).
        같은 필터 이름에 엔티티별 조건을 다는 방식이라 트랜잭션 매니저 변경 없음.
        다른 테넌트 Dataset을 읽는 필터 우회 경로는 `apiapplication/infra/PublishedDatasetQuery` 하나 (PUBLISHED만)
  - [x] FR-08 Open API: TenantContext를 채우지 않는다. 범위는 키의 dataset_id (#39·#41, 12/21).
        필터 우회 경로 추가: `openapi/infra/OpenApiKeyLookup`(JPQL, TenantContext 있으면 거부), `OpenApiDatasetQuery`(JdbcTemplate, 모든 쿼리에 `status = 'PUBLISHED'`), `DataRowQuery`(JdbcTemplate, 모든 쿼리에 `dataset_id = ?`. PUBLISHED는 같은 트랜잭션에서 먼저 확인)
  - [x] FR-10 사용량: `usage_daily`에 두 테넌트 컬럼 + 같은 `in` 필터 조건 (#46, 12/22). 조회는 엔티티 + 필터.
        필터 우회 경로 추가: `usage/infra/JdbcUsageDailyStore`(JdbcTemplate, 집계 배치 전용. `api_key`에서 두 테넌트 id를 읽어 upsert. `UsageAggregationService`가 TenantContext가 있으면 거부)
  - [x] FR-11 export worker: `TenantContext`를 쓰지 않는다. PUBLISHED를 확인하는 `OpenApiDatasetQuery`와 `DataRowQuery`로 읽는다 (#49, 12/29)

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/17 | TenantContext는 Security 체인 안 `OncePerRequestFilter`(Bearer 인증 뒤)에서 채우고 `finally`에서 비운다 | 컨트롤러 밖 예외에도 정리된다. worker·테스트는 `TenantContext.runAs`로 같은 방식 사용 |
| 12/17 | 필터는 트랜잭션 매니저에서 켠다: `doBegin` + `doGetTransaction`(참여 포함) | OSIV가 꺼져 있어 세션은 트랜잭션 시작 때 생긴다. AOP는 트랜잭션과 순서가 어긋나면 조용히 실패. 참여 경로는 테스트 @Transactional에서 필요함을 실제로 확인 |
| 12/17 | TenantContext가 비면 필터를 끈다(가입·로그인). 인증됐는데 tenantId 클레임이 없으면 401. 테넌트 소유 데이터 서비스는 `TenantContext.require()` | 로그인은 인증 전에 Member를 찾는다. 컨텍스트 없이 필터 꺼진 조회를 하지 않도록 서비스에서 한 번 더 막는다 |
| 12/17 | 필터 대상은 `Dataset`, `Member` | `tenant_id`가 있는 엔티티. `DatasetColumn`은 부모 경유, `data_row`는 JDBC |
| 12/17 | `findByIdAndTenantId` 대신 필터 기반 JPQL 단건 조회 (`findVisibleById`) | 직접 조건이 남아 있으면 필터가 고장 나도 테스트가 통과해 필터를 검증할 수 없다 (결함 주입으로 확인) |
| 12/17 | 404는 지금처럼 `BusinessException(NOT_FOUND)`, `DatasetService.getOwned` 한 곳에서 만든다 | common 변경 없이 다른 테넌트·없는 ID를 같은 응답으로 |
| 12/17 | 업로드·공개·폐기 서비스에서 `tenantId` 인자 제거 | 조회에 쓰이지 않는 인자가 남으면 그 값으로 거른다고 오해한다 |
| 12/17 | `@FilterDef`는 엔티티가 아니라 `common/tenant/package-info.java` | Member가 Dataset에 묶이지 않게. Boot 엔티티 스캔이 package-info를 읽는 것을 필터 동작 테스트로 확인 |
| 12/17 | 리포지토리 인터페이스에 `@Transactional(readOnly = true)` | 인터페이스에 선언한 쿼리 메서드는 Spring Data가 트랜잭션을 안 건다 → 서비스 밖에서 부르면 필터가 꺼진 채 실행됨 (`TenantFilterTest`가 처음 실패해서 발견). `save`는 영향 없음을 전체 테스트로 확인 |
| 12/17 | `@FilterDef(applyToLoadByKey)`는 기본값 **false로 둔다**. `findById`는 규칙(CLAUDE.md, `findVisibleById` 사용)으로 막는다 | 인큐베이팅 API. 지금 테넌트 엔티티를 `findById`로 조회하는 곳이 없다. 2개월 차 Breaker의 "`findById`로 바꿔 격리 깨기" 결함 주입 소재로 쓴다 |

### 참고: `@FilterDef(applyToLoadByKey = true)` (12/17 검토, 적용 안 함)
- Hibernate 7.4 `@FilterDef`에 `applyToLoadByKey` 속성이 있다 (기본 false, `@Incubating`)
  - javadoc: "Specifies that the filter should be applied to operations which fetch an entity by its identifier"
  - 켜면 `findById`/`em.find`와 `@ManyToOne` 로딩에도 필터가 걸린다. 걸러지는 to-one 연관이 생기면 `EntityFilterException`
- 장점: 실수로 `findById`를 써도 막힌다
- 단점: 인큐베이팅 API라 바뀔 수 있다. 필터 안 걸리는 경로가 줄어드는 대신 동작이 더 암묵적이 된다
- 기본값(false)을 유지한다. 학습 테스트 `findByIdIsNotFiltered`가 이 상태를 고정한다. 나중에 켜면 이 테스트의 기대값을 바꾼다

## 관련 파일 / 테이블

- 테이블: `dataset`, `member` (`tenant_id`). 스키마 변경 없음
- 새 파일: `src/main/java/com/datagate/common/tenant/`
  - `TenantContext`, `TenantContextFilter`, `TenantFilters`
  - `TenantFilterJpaTransactionManager`, `TenantFilterConfig`, `package-info`
- 수정 (승인받음)
  - `common/config/SecurityConfig` (필터 등록)
  - `dataset/domain/Dataset`, `member/domain/Member` (`@Filter`)
  - `dataset/infra/DatasetRepository`, `member/infra/MemberRepository`
  - `dataset/application/DatasetService`, `DatasetUploadService`, `dataset/api/DatasetController`
  - `dataset/infra/DataRowJdbcRepository` (주석)
- 테스트
  - 새 파일: `src/test/java/com/datagate/common/tenant/` 4개
  - 수정: `dataset/application/DatasetUploadServiceTest`, `dataset/perf/DatasetUploadPerfSupport`

## 주의사항

- **필터가 걸리지 않는 경로**: 테넌트 소유 엔티티를 이 경로로 조회하지 않는다. 써야 하면 이유를 주석과 PR에 쓴다
  - `findById`/`em.find`, `getReferenceById`, LAZY `@ManyToOne` 로딩
  - 네이티브 쿼리, `JdbcTemplate`(`DataRowJdbcRepository`)
    - 허용된 예외: `PublishedDatasetQuery`(FR-06 공개 카탈로그·신청 대상 행 잠금). 다른 테넌트의 PUBLISHED 데이터셋 메타데이터만 읽는다 (`api-application.md` 결정 ①·D)
    - 허용된 예외: `JdbcUsageDailyStore`(FR-10 집계 배치). TenantContext 없이만 실행 (`usage.md`)
  - **트랜잭션 밖 쿼리 메서드**: 리포지토리 타입에 `@Transactional(readOnly = true)`가 없으면 해당
- 새 테넌트 소유 엔티티를 만들면 `@Filter(name = TenantFilters.NAME, condition = TenantFilters.CONDITION)`을 달고, 리포지토리 타입에 `@Transactional(readOnly = true)`를 단다
- TenantContext는 **트랜잭션을 시작하기 전에** 채운다. 이미 시작된 트랜잭션 안에서 채우면 다음 `getTransaction`(서비스·리포지토리 호출) 때 반영된다
- `DataRowJdbcRepository`에는 `DatasetService.getOwned`로 소유를 확인한 데이터셋의 id만 넘긴다
- 서비스를 직접 부르는 테스트는 `TenantContext.callAs(tenantId, ...)`로 감싼다. 감싸지 않으면 `IllegalStateException`
- 필터를 검증하는 테스트는 `@Transactional`을 걸지 않는 쪽(`TenantIsolationIntegrationTest`)이 실제 요청 경로다
