# 사용량 제한 (FR-09 완료)

- 기준일: 2026-12-22 (main `6ff747b`, PR #44 머지 후). **FR-09 세션 종료**
- 이슈: [#9](https://github.com/yuseon7667/dataGate/issues/9) [FR-09] 사용량 제한 — 닫힘 (#43). 중복 이슈 #10은 12/21 닫음 ("#9와 중복")
- 관련 PR: [#43](https://github.com/yuseon7667/dataGate/pull/43) FR-09 Open API 사용량 제한 — 머지됨 (squash, 12/22). CLAUDE.md 기능 목록 추가 커밋도 이 PR에 포함 / [#44](https://github.com/yuseon7667/dataGate/pull/44) 인수인계 문서 반영 — 머지됨 (12/22)
- 다음 기능: [#11](https://github.com/yuseon7667/dataGate/issues/11) [FR-10] 사용량 집계 (선택) — 아래 "FR-10에 넘길 것" — 완료 (#46, 12/22). 자세한 건 `usage.md`
- 일정 (Notion ①): 12/23 Redis rate limit(INCR + TTL), 429 + X-RateLimit-Remaining (FR-09) / 12/24 rate limit 경계값 테스트, usage_daily 집계 배치 (FR-10). FR-09는 경계값 테스트까지 12/21~22에 끝냄. Notion ① 12/23 항목에는 메모를 남기지 않기로 함 (12/22 사용자 결정)

## 목표

API 키로 Open API(`/open-api/**`)를 호출할 때 요금제 한도를 넘으면 429를 돌려준다.
완료 기준 (Notion ③): **요금제 한도 초과 시 429, X-RateLimit-Remaining 헤더**
FR-10 완료 기준 (참고): 키별 일일 호출 수 저장·조회

### 다른 기능에서 넘겨받은 조건
- `open-api.md`: `/open-api/**` 전용 SecurityFilterChain(`OpenApiSecurityConfig`, `@Order(1)`). `ApiKeyAuthenticationFilter`는 키가 맞을 때만 `ApiKeyAuthentication`을 넣고, 아니면 넘겨서 EntryPoint가 401
- `open-api.md`: 체인의 필터는 `@Component`로 만들지 않는다 (서블릿 필터로 중복 등록됨)
- `auth.md`: 가입하면 테넌트는 FREE 요금제
- `project-setup.md`: `spring-boot-starter-data-redis`, `TestcontainersConfiguration`의 Redis 7 → FR-09가 Redis를 쓰는 첫 코드

## PR 계획

- [x] 계획 확정 (12/21)
- [x] 학습 테스트 `RedisRateLimitLearningTest` 9개
- [x] 구현·테스트·결함 주입 (12/21)
- [x] PR [#43](https://github.com/yuseon7667/dataGate/pull/43) `FR-09 Open API 사용량 제한` 머지 (12/22, `dec2e7e`). 이슈 #9 닫힘
- [x] PR [#44](https://github.com/yuseon7667/dataGate/pull/44) 인수인계 문서 반영 머지 (12/22, `6ff747b`)

## 완료된 것

### 학습 테스트 `openapi/infra/RedisRateLimitLearningTest` (9개)
- Testcontainers Redis에 실제로 붙는다: 연결 팩토리의 host·port = 컨테이너의 host·매핑 포트 (docker compose Redis 아님). `StringRedisTemplate`은 자동 등록된다
- INCR: 없는 키 → 1, 값은 문자열 `"2"`로 저장. TTL: 없는 키 -2, INCR만 한 키 -1(만료 없음)
- Lua 스크립트: 한도 3 → 1, 2, 3, -1, -1이고 값은 3에서 멈춤. 첫 호출에 TTL 48시간. 한도 0이면 키를 만들지 않음. 20개 동시 실행 → 정확히 3개 통과
- Lettuce 명령 타임아웃 기본값 **60초** → `spring.data.redis.timeout: 200ms` 설정 (적용됐는지도 이 테스트가 확인)
- Redis에 못 붙으면 `RedisConnectionFailureException`(`DataAccessException` 하위)

### 구현 (PR #43, 12/22 머지)
- `openapi/domain/RateLimitWindow`: 하루 고정 창. `of(now, zone)` → 날짜·다음 자정(resetAt), `secondsUntilReset`(올림)
- `openapi/domain/RateLimitDecision`: allowed, limit, remaining, resetEpochSeconds, retryAfterSeconds
- `openapi/application/RateLimitCounter` (인터페이스, `REJECTED = -1`) ← `openapi/infra/RedisRateLimitCounter` (Lua 스크립트, 키 `rate:{apiKeyId}:{yyyyMMdd}`, TTL 48h)
- `openapi/application/RateLimiter`: 요금제 한도 → 카운터 → 판정. `DataAccessException`이면 `Optional.empty()`(fail-open, WARN 한 줄). 다른 예외는 그대로 던진다
- `openapi/application/RateLimitProperties` + `RateLimitConfig`: `datagate.rate-limit.zone`, `daily-limits.{FREE,BASIC,PRO}`. 요금제가 빠지거나 1 미만이면 기동 실패
- `openapi/api/RateLimitFilter`: 인증 안 됨 → 그냥 통과(뒤에서 401). 허용 → `X-RateLimit-Limit/Remaining/Reset` + 다음으로. 거부 → 429 + 같은 헤더 + `Retry-After` + `{"code":"RATE_LIMIT_EXCEEDED","message":"일일 호출 한도를 초과했습니다."}`. fail-open → 헤더 없이 통과
- open-api 코드 변경 (12/21 사용자 허락): `OpenApiKeyLookup` JPQL에 `join Tenant t on t.id = k.applicantTenantId`, `t.plan` (쿼리 수 그대로 1개) / `OpenApiPrincipal`에 `plan` / `OpenApiSecurityConfig`에 `addFilterAfter(RateLimitFilter, ApiKeyAuthenticationFilter.class)`. FR-08 테스트 2곳은 생성자 인자만 추가
- `application.yml`: `spring.data.redis.timeout: 200ms`, `datagate.rate-limit` (Asia/Seoul, 1000/10000/100000)

### 테스트 (+33, 학습 테스트 9개 별도)
- 단위: `RateLimitWindowTest` 5 (23:59:59.999/00:00 경계, UTC 15:00 = KST 다음 날, 올림), `RateLimitPropertiesTest` 4, `RateLimiterTest` 7 (메모리 가짜 카운터: 경계, 요금제, KST 날짜, 다음 날, fail-open, 다른 예외는 전파), `RateLimitFilterTest` 4 (서블릿 목: 미인증·허용·429·fail-open)
- `RedisRateLimitCounterTest` 4 (Testcontainers): 키 형식, 한도에서 멈춤, TTL 48h, 날짜별
- `OpenApiRateLimitIntegrationTest` 9 (실제 체인, 이 클래스만 FREE 3 / BASIC 5, `@Primary MutableClock`)
  - 1·2·3번째 200 (Remaining 2·1·0), 4·5번째 429 + 헤더·본문, Redis 값 3
  - 메타·행 조회가 한도 공유, 23:59:59에 429(Retry-After 1) → 1초 뒤 200
  - 키별, 401은 안 셈(헤더 없음), 404·400은 셈
  - 소유 테넌트 PRO여도 신청 테넌트 FREE 한도, BASIC 변경 즉시 반영, 같은 날 업그레이드 시 카운트 유지
  - 동시 20개 → 200 정확히 3개, 429 17개
- 결함 주입 8개 → 모두 잡음: Lua `>=`→`>`(6 실패), EXPIRE 제거(1), 소유 테넌트로 조인(2), Clock 시간대 사용(2), 모든 예외 fail-open(1), Java GET→INCR 비원자(동시성 1, sleep 없이 3/3회 실패), 429 뒤 체인 진행(1), 필터를 인증 앞에(9)
- 전체 `./gradlew test` 501개 통과, JaCoCo 라인 97.6% (1240/1271)

## 남은 것

- [x] PR #43 머지 (12/22), 이 문서·`open-api.md` 갱신 (#44, 12/22)
- [x] `docs/ai-log.md` W52 FR-09 항목 작성 (12/22). **커밋하지 않음**: 주말 회고(12/27) 때 그 주 항목과 함께 chore PR로 올린다 (사용자 결정)
- [x] 4주차 k6 측정(NFR-03) 때 한도 처리 (12/30): 측정용 임시 앱에서만 환경변수로 FREE 한도를 10억으로 늘렸다. 운영 한도는 그대로다. VU 50 × 5분은 PRO 100,000도 넘을 수 있다
- [x] (FR-10) 다음 날 `rate:*:{어제}` 키를 SCAN으로 읽어 `usage_daily`에 upsert → #46에서 구현 (12/22). 매시 10분 덮어쓰기 upsert, 0행은 저장하지 않음

## FR-10에 넘길 것

FR-10(사용량 집계, 선택)은 새 세션·새 handoff 문서(`usage`)에서 시작한다. FR-09가 Redis에 남기는 것:

- 키 `rate:{apiKeyId}:{yyyyMMdd}`, 값은 **그날 허용된 호출 수**(문자열 숫자). 거부(429)·401은 들어 있지 않다
- 날짜는 **Asia/Seoul** 기준 (`datagate.rate-limit.zone`). 배치도 같은 시간대로 "어제"를 계산해야 한다
- TTL은 첫 호출 시각부터 **48시간**. 어제 첫 호출이 00:00이었다면 내일 00:00에 사라지므로, 배치는 자정 이후 **24시간 안**에 돌아야 안전하다
- 호출이 없던 날·키는 Redis 키가 없다 (0행으로 저장할지 FR-10에서 정한다)
- 키 목록은 `KEYS`가 아니라 `SCAN`으로 읽는다 (`KEYS`는 Redis를 멈춘다). 키 형식을 만드는 곳은 `RedisRateLimitCounter.key(apiKeyId, date)` 하나다
- Redis 장애로 통과(fail-open)한 호출은 세지 않았으니 그동안의 집계는 실제보다 적다
- Redis가 재시작되면 메모리 값이 사라질 수 있다 (docker-compose Redis에 영속화 설정을 했는지는 확인하지 않았다)

→ FR-10 반영 (#46): `RedisRateLimitCounter`에 `keyPattern(date)`·`parseApiKeyId(key, date)` 추가 (FR-10 세션에서 사용자 허락). 키를 만드는 곳과 읽는 곳이 모두 이 클래스다

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/21 | 1. 한도는 키의 **신청 테넌트**(`api_key.applicant_tenant_id`) 요금제로 정한다 | 호출하는 쪽이 산 요금제만큼 호출한다 |
| 12/21 | 2. Redis 장애 시 **통과(fail-open)** + WARN 로그. `DataAccessException`만 잡는다 | 사용량 제한은 보호 장치라 Redis 장애로 Open API 전체를 막지 않는다. 대가: 장애 동안 한도 없음 (7주차 AG-07). 그 외 예외는 버그라 숨기지 않는다 |
| 12/21 | 3. **API 키별, 하루 고정 창** (Asia/Seoul 자정 기준) | `TenantPlan`의 "일 호출 한도", FR-10 "키별 일일 호출 수"와 단위를 맞춘다. 서버가 UTC여도 한국 자정에 바뀐다 |
| 12/21 | 4. Redis 키 `rate:{apiKeyId}:{yyyyMMdd}`, **하루 경계는 키의 날짜**, TTL 48h는 청소용 | 자정 리셋 작업이 없다. FR-10 배치가 전날 키를 읽을 수 있다. **키 형식·TTL은 FR-10과의 약속** |
| 12/21 | 5. 확인 + INCR + 첫 호출 EXPIRE를 **Lua 스크립트 하나**로 | 명령을 나누면 동시 요청이 한도를 넘고(결함 주입으로 확인), EXPIRE 누락 키가 남는다 |
| 12/21 | 6. **거부된 호출은 세지 않는다** | 카운트 = 오늘 허용된 호출 수 = FR-10 집계 값 |
| 12/21 | 7. 한도 FREE 1,000 / BASIC 10,000 / PRO 100,000 (yml). 1 미만·누락은 기동 실패 | rows 최대 1,000행 → FREE도 하루 100만 행. 테스트·운영에서 코드 수정 없이 바꾼다 |
| 12/21 | 8. Redis 명령 타임아웃 200ms (`application.yml` 공통) | 기본 60초면 Redis가 느릴 때 모든 요청이 매달린다. 같은 호스트라 정상 응답은 1ms 미만 |
| 12/21 | 9. 응답 헤더 `X-RateLimit-Limit/Remaining/Reset`(200·429), `Retry-After`(429만). fail-open이면 헤더 없음 | Remaining은 완료 기준, 나머지는 공개 API 관례. 모르는 값은 주지 않는다 |
| 12/21 | 10. 필터는 인증 바로 다음. 401은 세지 않고, 인증 뒤 400·404는 센다 | 키를 모르면 누구의 한도인지 모른다. 컨트롤러까지 간 호출은 서버 자원을 쓴 호출이다 |
| 12/21 | 11. 요금제는 인증 쿼리(`OpenApiKeyLookup`)에 tenant 조인으로 같이 읽는다 | 호출마다 DB 쿼리가 늘지 않는다. 요금제 변경은 다음 호출부터 반영 |
| 12/21 | 12. test 프로필 한도는 운영 값 그대로, 낮은 한도는 `OpenApiRateLimitIntegrationTest`에서만 `properties`로 | FR-08 테스트가 키 하나로 여러 번 호출해 429에 걸리지 않게 |

### 아직 안 정한 것

- 없음

## 관련 파일 / 테이블

- 테이블: `tenant.plan`(V1), `api_key.applicant_tenant_id`(V6). 스키마 변경 없음
- `src/main/java/com/datagate/openapi/`
  - `domain/RateLimitWindow`, `domain/RateLimitDecision`
  - `application/RateLimiter`, `application/RateLimitCounter`, `application/RateLimitProperties`, `application/RateLimitConfig`
  - `infra/RedisRateLimitCounter`
  - `api/RateLimitFilter`
  - 변경: `infra/OpenApiKeyLookup`, `domain/OpenApiPrincipal`, `application/ApiKeyAuthenticator`, `api/OpenApiSecurityConfig`
- `src/main/resources/application.yml` (`spring.data.redis.timeout`, `datagate.rate-limit`)
- 테스트: `src/test/java/com/datagate/openapi/` (`domain/RateLimitWindowTest`, `application/RateLimitPropertiesTest`, `application/RateLimiterTest`, `api/RateLimitFilterTest`, `api/OpenApiRateLimitIntegrationTest`, `infra/RedisRateLimitCounterTest`, `infra/RedisRateLimitLearningTest`, `support/MutableClock`)

## 주의사항

- Lua 스크립트를 Java 명령 여러 개(GET → INCR → EXPIRE)로 쪼개지 않는다. 동시성 테스트가 깨진다
- Redis 키 형식·TTL을 바꾸면 FR-10 배치도 바꿔야 한다 (`RedisRateLimitCounter` 주석). `keyPattern`·`parseApiKeyId`도 같이 바꾸고 `usage` 테스트를 돌린다. 배치는 매시 재시도라 TTL을 24시간 아래로 줄이면 어제 키를 놓친다
- 하루 경계는 `datagate.rate-limit.zone`이다. `Clock`의 시간대(JVM 기본)를 쓰지 않는다
- `RateLimitFilter`는 `@Component`로 만들지 않는다
- fail-open에서 `RuntimeException` 전체를 잡지 않는다. 버그가 "Redis 장애"로 숨는다
- `@Primary MutableClock`을 쓰는 통합 테스트는 별도 Spring 컨텍스트를 띄운다 (컨테이너 포함). 시각을 하루 넘기면 JWT(1시간)는 만료되니, 로그인·발급은 시각을 옮기기 전에 한다
- `TenantPlan` 주석("요금제별 일 호출 한도는 3주차 FR-09에서 정한다")은 tenant 기능 코드라 고치지 않았다. 지금은 `datagate.rate-limit.daily-limits`에 있다
