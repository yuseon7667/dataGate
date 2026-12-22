# 사용량 집계 (FR-10 완료)

- 기준일: 2026-12-22 (main `5bedaf7`, PR #46 머지 후). **FR-10 세션 종료**
- 관련 PR: [#46](https://github.com/yuseon7667/dataGate/pull/46) FR-10 API 키 일일 사용량 집계·조회 — 머지됨 (squash, 12/22). CLAUDE.md 기능 목록 추가 커밋도 이 PR에 포함
- 이슈: [#11](https://github.com/yuseon7667/dataGate/issues/11) [FR-10] 사용량 집계 (라벨: 3주, **선택**) — 닫힘 (#46)
- 일정 (Notion ①): 12/24(목) rate limit 경계값 테스트, usage_daily 집계 배치 (FR-10). 경계값 테스트는 FR-09에서 12/21에 끝냄. 12/26부터 FR-11(필수)
- 완료 기준 (Notion ③): **키별 일일 호출 수 저장·조회**. 이를 넘는 기능은 제안만 한다 (아래 "범위 밖")

## 목표

FR-09가 Redis에 세는 키별 일일 호출 수를 MySQL `usage_daily`로 옮겨 저장하고, 테넌트가 조회할 수 있게 한다.

### 다른 기능에서 넘겨받은 조건
- `rate-limit.md` "FR-10에 넘길 것": Redis 키 `rate:{apiKeyId}:{yyyyMMdd}`, 값 = 그날 **허용된** 호출 수(429·401 제외), 날짜는 `datagate.rate-limit.zone`(Asia/Seoul), TTL 48h(첫 호출부터). 키 형식은 `RedisRateLimitCounter` 한 곳
- `rate-limit.md`: Redis 장애 시 Open API는 fail-open → 그동안의 호출은 Redis에 없다 (집계에서도 빠짐)
- `tenant-isolation.md`: 새 테넌트 소유 엔티티는 `@Filter(TenantFilters)` + 리포지토리 타입 `@Transactional(readOnly = true)`
- `api-application.md`: `api_key`의 두 테넌트 컬럼 + `:tenantId in (...)` 필터(결정 N). 이용자는 키를 `applicationId`로 다룬다. 결정 R: cron 설정값, 테스트는 `"-"`
- Notion ERD 3-8 UsageDaily: `api_key_id`, `usage_date`, `call_count`, PK `(api_key_id, usage_date)`

## PR 계획

- [x] 계획 확정 (12/22, 추천안 전부 채택. C(rate-limit 코드 수정)·D 사용자 허락)
- [x] 학습 테스트 9개 (SCAN 5, upsert 4)
- [x] 구현·테스트·결함 주입 (12/22)
- [x] 커밋·PR `FR-10 API 키 일일 사용량 집계·조회` (CLAUDE.md chore 커밋 포함) — #46 머지 (12/22), 이슈 #11 닫힘
- [x] 머지 뒤 `rate-limit.md` "남은 것"의 FR-10 항목 체크, `tenant-isolation.md` 필터 우회 경로에 `JdbcUsageDailyStore` 추가 (chore PR, 12/22)

## 완료된 것

### 학습 테스트 (`usage/infra/`)
- `RedisScanLearningTest` 5 (Spring Data Redis **4.2.0**)
  - `StringRedisTemplate.scan(ScanOptions)` → `Cursor<String>`. COUNT 10이어도 키 250개를 끝까지 돈다
  - MATCH `접두사:*:20261221`은 다른 날짜를 섞지 않는다. TTL 걸린 키도 나오고, 맞는 키가 없으면 빈 결과
  - try-with-resources로 닫으면 `isClosed()` true. `multiGet`은 키 순서대로, 없는 키 자리는 null
- `UpsertLearningTest` 4 (MySQL 8.4 + Connector/J)
  - 행 별칭 `INSERT ... AS new ON DUPLICATE KEY UPDATE c = new.c` 동작, 같은 값 재실행해도 결과 같음
  - `VALUES(c)`는 아직 되지만 **경고 1287(deprecated)**, 행 별칭은 경고 없음
  - 영향 행 수: insert 1 / 변경 2 / **같은 값 1** (Connector/J 기본값이 "찾은 행"이라 서버 기준 0이 아님)
  - `rewriteBatchedStatements=true` batchUpdate 결과는 **모두 -2(SUCCESS_NO_INFO)** → 배치는 영향 행 수에 기대지 않는다

### 구현
- `V7__create_usage_daily.sql`: ERD + `owner_tenant_id`·`applicant_tenant_id`. PK `(api_key_id, usage_date)`, FK api_key·tenant
- `usage/domain`
  - `UsageDaily`(`@IdClass(UsageDailyId)`, `@Immutable`, `@Filter` 두 컬럼 조건)
  - `UsagePeriod`(from·to 포함, 최대 31일, 문자열 파싱)
  - `UsageDates.yesterday(clock, zone)`
- `usage/application`
  - `DailyCallCountSource`, `UsageDailyStore`: 인터페이스. 단위 테스트에서 메모리 가짜로 바꾼다
  - `UsageAggregationService.aggregate(date)`: TenantContext 있으면 거부 → Redis 읽기(`DataAccessException`이면 WARN + 저장 0, 결과 `sourceUnavailable`) → api_key에서 테넌트 조회 → 없는 키는 WARN 후 건너뜀 → upsert. `aggregateYesterday()`는 rate-limit zone 기준 어제
  - `UsageAggregationScheduler`: `@Scheduled(cron = "${datagate.usage.aggregate-cron}")`
  - `UsageQueryService.daily(applicationId, period)`: `TenantContext.require()` → 키 ID(필터 적용) 없으면 404 → 기간 조회
- `usage/infra`
  - `RedisDailyCallCountSource`: SCAN(COUNT 1000) → Set → MGET 1000개씩. null·형식 다른 키·숫자 아닌 값은 건너뜀
  - `JdbcUsageDailyStore`: `api_key` IN 조회(NamedParameterJdbcTemplate), upsert `batchUpdate(sql, List<Object[]>)`
    - `batchUpdate(sql, Collection, int, setter)`는 Spring 7.1에서 deprecated라 쓰지 않음
  - `UsageDailyRepository`: 기간 조회 + JPQL `select k.id from ApiKey k where k.applicationId = :id` (ApiKey 필터 적용, apikey 코드 무수정)
- `usage/api`
  - `UsageController` `GET /api/applications/{applicationId}/api-key/usage?from=&to=`
  - 응답 `{applicationId, from, to, days[{usageDate, callCount}]}`
- rate-limit 코드 변경 (12/22 사용자 허락)
  - `RedisRateLimitCounter`에 `keyPattern(date)`, `parseApiKeyId(key, date)` 추가 (ASCII 숫자만, 1 이상, long 범위)
  - `RedisRateLimitCounterTest` +2
- 설정
  - `application.yml`: `datagate.usage.aggregate-cron: "0 10 * * * *"`
  - `application-test.yml`: `"-"`
- CLAUDE.md: 기능 목록에 `usage`, 패키지 구조에 `usage` 한 줄

### 테스트 (+52: 학습 9, 그 외 43)
- 단위
  - `UsagePeriodTest` 11: 31/32일, from=to, from>to, 누락·형식·없는 날짜
  - `UsageDatesTest` 3: KST 자정 경계(UTC 15:00), Clock 시간대 무시, 연 경계
  - `UsageAggregationServiceTest` 8
    - Redis 장애 시 저장 0
    - 다른 예외·DB 오류는 전파
    - 모르는 키 건너뜀, 호출 없으면 DB 안 건드림
    - TenantContext 거부, 스케줄러·aggregateYesterday가 KST 어제
- `UsageAggregationIntegrationTest` 6 (실제 FR-09 카운터로 만든 키)
  - 두 번 돌려도 행·값 같음, 테넌트 컬럼
  - 재실행 시 덮어쓰기(3 → 5, 8 아님)
  - 그날 키만 집계, Redis 키가 사라진 뒤 재실행해도 0으로 안 덮음
  - 모르는 ID 건너뜀, cron 꺼짐
- `UsageApiIntegrationTest` 13
  - 신청·소유 테넌트 200 (집계된 날만, 오름차순, 경계 포함)
  - 제3 테넌트·키 미발급 404(없는 ID와 본문 같음)
  - 400 ×5, 31일 200, 401
  - `UsageDaily` 필터 직접 확인, 쿼리 수 2 고정(`QueryCounter`)
- 결함 주입 8개 → 모두 잡음 (실패 테스트 수)
  - `@Filter` 제거 1
  - Clock 시간대로 어제 계산 4
  - upsert → INSERT 2
  - 덮어쓰기 → 누적 2
  - 31일 상한 제거 2
  - 모든 예외 삼킴 1
  - 키 조회를 네이티브 쿼리로(필터 우회) 1
  - SCAN 패턴 날짜 어긋남 10
- 전체 `./gradlew test` **553개 통과**, JaCoCo 라인 **96.5%** (1380/1430)

## 남은 것

- [x] PR #46 머지 (12/22). `docs/ai-log.md`는 넣지 않았다 (주말 chore PR)
- [x] 다른 기능 handoff 반영 (chore PR, 12/22): `rate-limit.md`(FR-10 항목 완료, `RedisRateLimitCounter` 추가 메서드), `tenant-isolation.md`(필터 우회 경로)
- [ ] (확인 안 함) cron이 실제 시각에 도는지. FR-07과 같이 생략
- [ ] (확인 안 함) docker-compose Redis 영속화 설정: `docker compose exec redis redis-cli CONFIG GET save` / `CONFIG GET appendonly`. 볼륨이 없어 `docker compose down`이면 확실히 사라진다. 운영 compose는 4주차에 정한다

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/22 | 1. `usage_daily`에 `owner_tenant_id`·`applicant_tenant_id`를 두고 api_key와 같은 필터 | 부모(api_key) 경유 확인만 하면 조회 쿼리에 필터가 안 걸리고, 확인을 빠뜨리면 바로 노출된다. 대가: 배치가 api_key에서 테넌트를 읽는 쿼리 1개 |
| 12/22 | 2. 집계는 **매시 10분에 "어제"(KST)를 upsert**, cron `datagate.usage.aggregate-cron`, 테스트 `"-"` | 어제 키는 빨라야 오늘 24:00 만료 → 오늘 안에 24번 재시도. 매시 10분은 KST·UTC 같은 순간이라 cron zone 불필요. "어제"는 rate-limit zone으로 계산 |
| 12/22 | 3. Redis 키 형식 읽기(`keyPattern`·`parseApiKeyId`)도 `RedisRateLimitCounter`에 둔다 (rate-limit 코드 수정, 사용자 허락) | 형식을 쓰는 곳과 읽는 곳이 한 클래스. 통합 테스트는 실제 카운터로 키를 만든다 |
| 12/22 | 4. 호출 없는 키는 **0행을 만들지 않는다**. 값은 Redis 값으로 **덮어쓴다** | 0행을 만들려면 ACTIVE 키 전체를 읽어야 한다. 덮어쓰기라 재실행이 멱등. Redis에서 사라진 키는 건드리지 않아 0으로 덮이지 않는다 |
| 12/22 | 5. 서버 여러 대 중복 실행 방지(ShedLock)는 이번에 하지 않는다 | EC2 한 대. upsert 덮어쓰기라 동시에 두 번 돌아도 결과가 같다 (api-application 결정 R과 같은 논리) |
| 12/22 | 6. Redis 장애(`DataAccessException`)면 WARN + 저장 0, 다음 실행이 재시도. 다른 예외·DB 오류는 던진다 | FR-09 결정 2와 같이 버그를 장애로 숨기지 않는다 |
| 12/22 | 7. 조회 `GET /api/applications/{applicationId}/api-key/usage?from=&to=`, **소유·신청 테넌트 모두, 역할 무관** | 이용자는 키를 신청 ID로 다룬다. 신청자는 자기 사용량, 제공자는 자기 데이터 사용량. 필터 조건과 같다 |
| 12/22 | 8. 기간 from·to 필수·포함, **최대 31일**, 오류는 400 `INVALID_INPUT`. 문자열로 받아 `UsagePeriod`에서 검증 | 스프링 바인딩 실패는 공통 예외 처리에 없어 응답 형식이 달라진다 (FR-08 RowQueryParams와 같은 방식, common 무수정) |
| 12/22 | 9. 응답은 **집계된 날만** (빈 날 0 채우지 않음), **오늘 값 없음** | 0을 채우면 "호출 없음"과 "아직 집계 안 됨"이 구분되지 않는다. 오늘 값(Redis)은 완료 기준 밖 |
| 12/22 | 10. 제3 테넌트·없는 신청·키 미발급은 같은 본문의 404 | 존재를 숨긴다 (FR-03 원칙) |
| 12/22 | 11. upsert는 행 별칭 `AS new` 문법 | `VALUES()`는 8.4에서 deprecated 경고 (학습 테스트) |

### 범위 밖 (제안만, 만들지 않음)
- 오늘 사용량(Redis 실시간 값) 합쳐 보여주기
- 테넌트 전체 합계·월별 집계, 빈 날 0 채우기
- ShedLock (서버 여러 대가 될 때)
- 날짜를 지정한 수동 재집계 API (TTL 48h가 지난 날은 어차피 복구 불가)

### 아직 안 정한 것

- 없음

## 관련 파일 / 테이블

- 테이블: `usage_daily` (V7). 읽기: `api_key`(V6)
- `src/main/java/com/datagate/usage/`
  - `domain/UsageDaily`, `domain/UsageDailyId`, `domain/UsagePeriod`, `domain/UsageDates`
  - `application/DailyCallCountSource`, `application/UsageDailyStore`
  - `application/UsageAggregationService`, `application/UsageAggregationResult`, `application/UsageAggregationScheduler`
  - `application/UsageQueryService`
  - `infra/RedisDailyCallCountSource`, `infra/JdbcUsageDailyStore`, `infra/UsageDailyRepository`
  - `api/UsageController`, `api/dto/DailyUsageResponse`
- 다른 기능 코드
  - 수정: `openapi/infra/RedisRateLimitCounter` (허락받음)
  - 읽기만: `openapi/application/RateLimitProperties`(zone), `apikey/domain/ApiKey`(JPQL)
- 설정: `application.yml`, `application-test.yml` (`datagate.usage.aggregate-cron`)
- 테스트: `src/test/java/com/datagate/usage/`
  - `domain/UsagePeriodTest`, `domain/UsageDatesTest`
  - `application/UsageAggregationServiceTest`, `application/UsageAggregationIntegrationTest`
  - `api/UsageApiIntegrationTest`
  - `infra/RedisScanLearningTest`, `infra/UpsertLearningTest`
  - `support/UsageFixture`
  - `openapi/infra/RedisRateLimitCounterTest` +2

## 주의사항

- `JdbcUsageDailyStore`는 **테넌트 필터가 안 걸리는 경로**다 (배치 전용, TenantContext 있으면 서비스가 거부). 요청 경로에서 쓰지 않는다
- "어제"는 `datagate.rate-limit.zone`으로 계산한다. `Clock` 시간대(JVM)를 쓰지 않는다 (결함 주입으로 확인)
- upsert를 누적(`+`)으로 바꾸지 않는다. 매시 재실행이라 바로 부풀려진다
- Redis 키 형식을 바꾸면 `RedisRateLimitCounter`의 `key`·`keyPattern`·`parseApiKeyId`를 같이 바꾼다
- `usage_daily`가 `api_key`를 FK로 참조한다. 테스트에서 키를 지우기 전에 usage_daily를 먼저 지운다 (`UsageFixture.cleanUp`)
- 날짜 경계 집계 테스트는 다른 테스트가 쓰지 않는 날짜(2026-11-28~12-02)를 쓴다. 공용 Redis에서 SCAN 결과가 섞이지 않게
- Redis 장애로 fail-open된 호출, TTL 48h가 지난 날은 집계할 수 없다 (집계 값 ≤ 실제 호출)
- `docs/ai-log.md` 작업 폴더 수정분은 이 기능 PR에 넣지 않는다 (주말 chore PR)
