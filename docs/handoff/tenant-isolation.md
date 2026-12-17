# 테넌트 데이터 격리 (FR-03)

- 기준일: 2026-12-17 (main `2c02b91`, 브랜치 `feat/fr-03-tenant-isolation`)
- 관련 PR: 아직 없음
- 이슈: [#3](https://github.com/yuseon7667/dataGate/issues/3) [FR-03]
- 일정 (Notion ①): 12/17 TenantContext + Hibernate Filter, 12/18 다른 테넌트 데이터 접근 차단 통합 테스트

## 목표

테넌트 소유 엔티티 조회에 Hibernate Filter(`tenant_id = :tenantId`)를 자동으로 걸어 다른 테넌트 데이터가 보이지 않게 한다.
완료 기준 (Notion ③): **다른 테넌트 데이터 조회 시 404, 통합 테스트 통과**.

## 완료된 것

- (없음)

## 남은 것

- [ ] `common/tenant`: `TenantContext`(ThreadLocal), `TenantContextFilter`(Security 체인), 트랜잭션 시작 시 필터 활성화
- [ ] `Dataset`, `Member`에 `@Filter`
- [ ] `findByIdAndTenantId` → 필터 기반 단건 조회로 교체, 404 생성 한 곳으로
- [ ] 테스트: TenantContext·필터 단위, 리포지토리 필터 동작(필터가 안 걸리는 경로 학습 테스트 포함), MockMvc 격리 통합 테스트
- [ ] 결함 주입 확인: 필터 활성화를 지우면 격리 테스트가 실패하는지
- [ ] 나중에 정할 것: FR-06 `api_application`(다른 테넌트 회원이 신청하는 구조), FR-08 Open API(API 키 요청의 TenantContext)

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/17 | TenantContext는 Security 체인 안 `OncePerRequestFilter`(Bearer 인증 뒤)에서 채우고 `finally`에서 비운다 | 컨트롤러 밖 예외에도 정리된다. worker·테스트는 `TenantContext.runAs`로 같은 방식 사용 |
| 12/17 | 필터는 `JpaTransactionManager.doBegin` 직후 켠다 | OSIV가 꺼져 있어 세션은 트랜잭션 시작 때 생긴다. AOP는 트랜잭션과 순서가 어긋나면 조용히 실패 |
| 12/17 | TenantContext가 비면 필터를 켜지 않는다(가입·로그인). 인증됐는데 tenantId 클레임이 없으면 401 | 로그인은 인증 전에 Member를 찾는다 |
| 12/17 | 필터 대상은 `Dataset`, `Member` | `tenant_id`가 있는 엔티티. `DatasetColumn`은 부모 경유, `data_row`는 JDBC |
| 12/17 | `findByIdAndTenantId` 대신 필터 기반 JPQL 단건 조회 | 직접 조건이 남아 있으면 필터가 고장 나도 테스트가 통과해 필터를 검증할 수 없다 |
| 12/17 | 404는 지금처럼 `BusinessException(NOT_FOUND)`, `DatasetService` 한 곳에서 만든다 | common 변경 없이 다른 테넌트·없는 ID를 같은 응답으로 |

## 관련 파일 / 테이블

- 테이블: `dataset`, `member` (`tenant_id`)

## 주의사항

- 필터가 걸리지 않는 경로: `findById`/`em.find`, `getReferenceById`, LAZY `@ManyToOne` 로딩, 네이티브 쿼리, `JdbcTemplate`(`DataRowJdbcRepository`)
  - 테넌트 소유 엔티티를 이 경로로 조회하지 않는다. 써야 하면 이유를 주석과 PR에 쓴다
- `DataRowJdbcRepository`에는 필터 기반 조회로 소유를 확인한 데이터셋의 id만 넘긴다
