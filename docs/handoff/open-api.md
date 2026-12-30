# Open API 데이터 조회 (FR-08 완료)

- 기준일: 2026-12-21 (main `0b2a48f`, PR B 머지 후)
- 이슈: [#8](https://github.com/yuseon7667/dataGate/issues/8) [FR-08] Open API 데이터 조회 — 닫힘 (#41)
- 관련 PR: [#39](https://github.com/yuseon7667/dataGate/pull/39) FR-08 Open API 키 인증 — 머지됨 (squash, 12/21), [#41](https://github.com/yuseon7667/dataGate/pull/41) FR-08 rows 조회 필터·커서 페이징 — 머지됨 (squash, 12/21)
- 일정 (Notion ①): 12/21 `/open-api/**` API 키 인증 필터 / 12/22 rows 조회 API: 동적 필터 + 커서 페이징. 둘 다 12/21에 끝냄 (12/22는 하루 앞당김)

## 목표

활용 신청이 승인되고 키를 발급받은 이용자가 API 키로 데이터셋 행(`data_row`)을 조회한다.
완료 기준 (Notion ③): **필터·커서 페이징 동작**

### 다른 기능에서 넘겨받은 조건
- `api-application.md`: 만료·폐기 키는 **401**. `ApiKeyGenerator.hash(원문)`으로 `key_hash`(UNIQUE)를 찾고 `ApiKey.isUsable(now)`로 판정한다(시각 기준). 인증에는 TenantContext가 없으니 해시로 찾는 쿼리를 새로 만들고 필터 우회 이유를 적는다
- `api-application.md`: **호출할 때마다 데이터셋이 PUBLISHED인지 확인**한다
- `tenant-isolation.md`: API 키 요청에서 TenantContext를 무엇으로 채울지 → 결정 2
- `dataset.md`: PUBLISHED 재업로드로 컬럼이 바뀌면 이용자 스키마가 깨질 수 있다 → 결정 9
- `api_key`에는 `dataset_id`가 없다. `api_application.dataset_id`를 거쳐 찾는다

## PR 계획

- [x] PR A `FR-08 Open API 키 인증` (#39 머지): `/open-api/**` 전용 SecurityFilterChain + API 키 인증 필터(401), 키의 데이터셋·PUBLISHED 확인(404), 동작 확인용 조회 API 1개
- [x] PR B `FR-08 rows 조회 필터·커서 페이징` (#41 머지)

## 완료된 것

### PR A: Open API 키 인증 (PR #39, 12/21 머지)
- `openapi/api/OpenApiSecurityConfig`: `/open-api/**` 전용 SecurityFilterChain(`@Order(1)`, `securityMatcher`). JWT는 받지 않는다
  - `ApiKeyAuthenticationFilter`(`X-API-Key`): 키가 맞을 때만 `ApiKeyAuthentication`을 넣고, 아니면 그냥 넘긴다 → `authenticated()`에서 막혀 EntryPoint가 401
  - 401은 EntryPoint 한 곳에서 만든다 (`AUTHENTICATION_FAILED`, "API 키가 없거나 올바르지 않습니다."). 헤더 없음·틀린 키·만료·폐기 본문 동일
  - 기본 체인 `common/config/SecurityConfig`는 주석 한 줄만 바꿈 (코드 변경 없음)
- `openapi/application/ApiKeyAuthenticator`: `ApiKeyGenerator.hash` → `OpenApiKeyLookup.findByHash` → `ApiKey.isUsable(now)` (Clock 빈)
- `openapi/infra/OpenApiKeyLookup`: JPQL 엔티티 조인 `ApiKey join ApiApplication on a.id = k.applicationId where k.keyHash = :hash`. TenantContext가 있으면 거부(`IllegalStateException`, `@Repository` 예외 변환으로 `InvalidDataAccessApiUsageException`에 감싸져 나온다)
- `openapi/infra/OpenApiDatasetQuery` (JdbcTemplate, 결정 10): `findPublished`(PUBLISHED 조건 포함), `findColumns`. source_name·소유 테넌트는 읽지 않는다
- `openapi/application/OpenApiDatasetService`: `principal.canAccess(경로 ID)` → 키의 datasetId로 `findPublished` → 둘 중 하나라도 아니면 같은 404
- API `GET /open-api/v1/datasets/{datasetId}` → 200 `{datasetId, name, datasetVersion, rowCount, columns[{ordinalPosition, stdName, dataType}]}`
- 테스트 +12
  - `OpenApiPrincipalTest` 1
  - `OpenApiAuthIntegrationTest` 11 (실제 가입·신청·승인·발급으로 받은 키): 200 응답 구조, 만료 1분 전 200, 401(헤더 없음·공백·틀린 키·대문자·형식만 맞는 키, 본문 동일), 시각상 만료(ACTIVE) 401, EXPIRED 401, 폐기 즉시 401, JWT로 Open API 401, API 키로 `/api/**` 401, 다른 데이터셋·DRAFT 404(없는 ID와 본문 동일), 발급 뒤 폐기된 데이터셋 404, TenantContext 있으면 키 조회 거부
- 결함 주입: `isUsable` 필터 제거(3 실패), 키 데이터셋 확인 제거(1 실패), `status = 'PUBLISHED'` 조건 제거(1 실패) → 모두 잡음
- 전체 `./gradlew test` 410개 통과, JaCoCo 라인 97.4% (1038/1066)

### PR B: rows 조회 필터·커서 페이징 (PR #41, 12/21 머지)
- 학습 테스트 `JsonValueComparisonLearningTest` 7 (계획 확정 전에 먼저 실행): JSON_UNQUOTE 결과는 `utf8mb4_bin`이고 대소문자는 구분하지만 **PAD SPACE라 뒤 공백을 무시**한다 → `COLLATE utf8mb4_0900_bin`(NO PAD)으로 정확히 비교 (결정 B-I)
- API `GET /open-api/v1/datasets/{datasetId}/rows?filter.{std_name}=값&size=&cursor=`
  - 200 `{datasetId, datasetVersion, rows[{rowNo, values{std_name: 값}}], size, hasNext, nextCursor}`. values는 컬럼 순서, nextCursor는 마지막 페이지에서 null
  - 400 `INVALID_INPUT`: 알 수 없는 파라미터, 같은 이름 중복, 없는 컬럼, 빈 컬럼명, size 범위 밖·숫자 아님, cursor 형식
  - 404: 키의 데이터셋 아님·PUBLISHED 아님 (**400보다 먼저** 확인), 409 `CURSOR_EXPIRED`: 커서 버전 ≠ 현재 버전
- `openapi/api/RowQueryParams`: 파라미터 해석 (`filter.` 접두사, size, cursor 외 400)
- `openapi/domain/RowCursor`: Base64URL `v{version}:{lastRowNo}`, 64자 제한, 버전·행 번호 1 이상
- `openapi/domain/RowFilters`: std_name → 값, `requireKnown(컬럼 목록)`
- `openapi/infra/DataRowQuery` (JdbcTemplate): `dataset_id = ? AND row_no > ?` + 필터마다 `JSON_UNQUOTE(JSON_EXTRACT(payload, ?)) = ? COLLATE utf8mb4_0900_bin` + `ORDER BY row_no LIMIT size+1`. 경로는 `$."std_name"`, 경로·값 모두 파라미터
- `OpenApiDatasetService.rows`: 같은 클래스에 추가해 `findAccessible`(404) 한 곳을 공유. readOnly 트랜잭션 안에서 버전과 행을 같은 스냅샷으로 읽는다. 쿼리 3개(데이터셋·컬럼·행)
- 테스트 +49
  - 단위: `RowCursorTest` 21, `RowQueryParamsTest` 5 (RowFilters 포함)
  - 학습 7
  - `OpenApiRowsIntegrationTest` 16 (6행 데이터: 대소문자 다른 행, 뒤 공백 행, 빈 칸 포함)
    - 기본 size 전체, size 2로 끝까지([1,2][3,4][5,6], 딱 맞는 마지막 페이지 hasNext=false), 컬럼 순서
    - 필터 정확 일치, AND, 필터 + 페이징, 빈 값, 0행·SQL 조각 값, 다른 데이터셋 행 안 섞임
    - 400 파라미터·size 경계(1·1000 / 0·1001·-1·문자·빈 값)·cursor 위조, 재업로드 뒤 409 후 새 버전 조회
    - 404·401·폐기 404, 404가 400보다 먼저, 쿼리 수 3 고정(필터 유무)
- 쿼리 수는 테스트 지원 `openapi/support/JdbcStatementCounter`(p6spy `SimpleJdbcEventListener` 빈)로 센다. Hibernate Statistics는 JdbcTemplate을 세지 못한다. p6spy는 이미 의존성에 있고 새 라이브러리 없음
- 테스트 지원 `openapi/support/OpenApiFixture`: 가입·공개·신청·승인·발급·정리. PR A의 `OpenApiAuthIntegrationTest`는 자체 helper 그대로 둠
- 결함 주입: `dataset_id` 조건 제거(8 실패), `row_no >` → `>=`(2), 허용 목록 검증 제거(1), 커서 버전 확인 제거(1), COLLATE 제거(3) → 모두 잡음
- 전체 `./gradlew test` 459개 통과, JaCoCo 라인 97.5% (1160/1190)

## 남은 것

- [x] PR A [#39](https://github.com/yuseon7667/dataGate/pull/39) 머지 (12/21, `128af75`). 이슈 #8은 PR B에서 닫는다
- [x] PR B [#41](https://github.com/yuseon7667/dataGate/pull/41) 머지 (12/21, `0b2a48f`). 이슈 #8 닫힘
- [x] Notion ① 12/22 항목에 "QueryDSL 대신 JdbcTemplate" 메모 추가 (12/21)
- [x] `api-application.md`(넘길 것 2개), `tenant-isolation.md`(나중에 정할 것) 갱신, `dataset.md`에 재업로드 정책 보류와 검토 메모 추가 (12/21)
- [x] NFR-03 k6 부하 측정 (12/30, EC2, README). VU 50 × 5분: 251.7 TPS, p95 376ms, 실패 0. 드문 값 필터는 VU 5에서 p95 591ms
  - `scripts/ec2-k6-env.sh`(서버에 임시 앱), `scripts/k6/open-api.js`(PC에서 부하). 임시 앱은 `Server: datagate-perf` 헤더를 보내고, k6는 이 헤더가 없으면(운영 앱이면) 시작하지 않는다
  - 측정 직후 여유 메모리 521MB / 1.9GB, 스왑 90MB
- [x] NFR-03 목표: VU 50 × 5분에서 p95 500ms 이하, 실패 0건 (12/30 사용자 결정). `open-api.js`의 threshold로 넣음

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/21 | 1. 키는 `X-API-Key` 헤더로 받는다 | `Authorization: Bearer`는 JWT가 쓴다. 두 인증을 헤더로 구분한다 |
| 12/21 | 2. Open API 요청은 **TenantContext를 채우지 않는다**. 키에서 얻은 `dataset_id`로만 조회한다 | 키 하나가 데이터셋 하나에 묶여 있다. 범위는 테넌트가 아니라 데이터셋이다 |
| 12/21 | 3. URL `GET /open-api/v1/datasets/{datasetId}/rows`. 키의 데이터셋과 다르면 404 | 경로만 보고 어떤 데이터인지 안다. 다른 데이터셋의 존재를 숨긴다 |
| 12/21 | 4. 데이터셋이 PUBLISHED가 아니면 **404** (호출마다 확인) | 폐기·미공개 데이터셋은 없는 것처럼. 키 문제가 아니므로 401이 아니다 |
| 12/21 | 5. 동적 필터는 **JdbcTemplate SQL 조립** (`JSON_UNQUOTE(JSON_EXTRACT(payload, ?))`). 필터 키는 `dataset_column.std_name` 목록에 있는 것만 허용 | `data_row`는 JPA 엔티티가 없고 값이 JSON이다. QueryDSL로 하려면 엔티티와 Hibernate 함수 등록이 필요하고 7.8 + Hibernate 7에서 되는지 확인되지 않았다. 허용 목록으로 SQL 인젝션을 막는다 |
| 12/21 | 6. 필터 연산자는 std_name **같음(eq)만, AND 결합** | 완료 기준을 가장 작게 충족. 범위 검색은 필요해지면 |
| 12/21 | 7. 커서는 `row_no` keyset + `dataset_version`을 담은 불투명 커서(Base64). 버전이 바뀌면 409 | offset은 뒤 페이지로 갈수록 느리다. PK `(dataset_id, row_no)`를 그대로 탄다. 재업로드 중간에 섞인 페이지를 주지 않는다 |
| 12/21 | 8. 응답 값은 원본 문자열 그대로 | 적재 결정(payload는 원본 문자열)과 같다. 타입 변환은 범위를 키운다 |
| 12/21 | 9. PUBLISHED 재업로드 컬럼 변경 정책은 보류 (12/21 사용자 재확인). 이번에는 커서 409만. 검토 내용은 `dataset.md` "보류: PUBLISHED 재업로드 정책" | 7번으로 페이지 사이 섞임은 막는다. 컬럼 변경 거부는 dataset 기능 코드를 바꿔야 한다 |
| 12/21 | 10. Open API용 Dataset 필터 우회 쿼리는 **openapi 패키지의 새 클래스** `OpenApiDatasetQuery`(JdbcTemplate). 모든 쿼리에 `status = 'PUBLISHED'` | apiapplication 코드를 바꾸지 않고 openapi → apiapplication 의존을 만들지 않는다. 상태 확인과 조회를 한 쿼리로. 우회 경로는 `PublishedDatasetQuery`(카탈로그·신청)와 이것 2곳 |
| 12/21 | 11. PR A의 조회 API는 데이터셋 메타 `GET /open-api/v1/datasets/{datasetId}` (이름·버전·행 수·컬럼 stdName·dataType) | 이용자가 PR B 필터에 쓸 std_name을 여기서 안다 |

| 12/21 | B-A. 필터 파라미터는 `filter.{std_name}=값` | `?{std_name}=`은 std_name이 `size`·`cursor`면 예약어와 겹친다. `filter[x]`는 대괄호를 인코딩하지 않으면 Tomcat이 거부할 수 있다 |
| 12/21 | B-B. 커서는 서명하지 않는다 (Base64URL `v{version}:{lastRowNo}`) | 조작해도 키의 데이터셋 안에서 시작 위치만 바뀐다 |
| 12/21 | B-C. size 기본 100, 최대 1000, 범위 밖 400 | 행 데이터는 작고 외부 이용자는 많이 가져간다 |
| 12/21 | B-D. 알 수 없는 파라미터·같은 키 중복은 400 | 오타 필터를 조용히 무시하면 전체 행이 나가 결과를 오해한다 |
| 12/21 | B-E. 커서 버전 불일치는 409 `CURSOR_EXPIRED` | 재업로드 뒤에는 처음부터 다시 조회해야 한다는 뜻을 코드로 구분 |
| 12/21 | B-F. 커서는 위치만 기억한다 (필터를 바꿔도 막지 않음) | 단순하게. 결과가 이상하면 이용자 책임 |
| 12/21 | B-G. 빈 값 필터 `filter.x=` 허용 (빈 칸인 행) | CSV 빈 칸은 `""`로 저장된다 |
| 12/21 | B-H. 응답 `values`는 std_name → 값 객체, 컬럼 순서대로 | MySQL JSON은 키 순서를 바꿔 저장하므로 컬럼 ordinal 순서로 다시 맞춘다 |
| 12/21 | B-I. 같음 비교에 `COLLATE utf8mb4_0900_bin`을 붙인다 → 대소문자·뒤 공백까지 정확히 같아야 일치 | 학습 테스트 `JsonValueComparisonLearningTest`: JSON_UNQUOTE 결과는 `utf8mb4_bin`(PAD SPACE)이라 그대로 두면 `'강남 '`이 `'강남'`과 일치한다. 0900_bin은 NO PAD |

### 아직 안 정한 것

- 없음

## 관련 파일 / 테이블

- 테이블: `api_key`(V6), `api_application`(V5), `dataset`·`dataset_column`(V3), `data_row`(V4). 스키마 변경 예정 없음
- `src/main/java/com/datagate/openapi/`
  - `domain/OpenApiPrincipal`, `domain/RowCursor`, `domain/RowFilters`
  - `application/ApiKeyAuthenticator`, `application/OpenApiDatasetService`
  - `infra/OpenApiKeyLookup`, `infra/OpenApiDatasetQuery`, `infra/DataRowQuery` (필터 우회·필터 없는 경로, 이유는 클래스 주석)
  - `api/OpenApiSecurityConfig`, `api/ApiKeyAuthenticationFilter`, `api/ApiKeyAuthentication`, `api/OpenApiController`, `api/RowQueryParams`, `api/dto/OpenApiDatasetResponse`, `api/dto/RowPageResponse`
- 공통: `common/config/SecurityConfig` 주석만 수정. 보안 체인은 openapi 패키지에 따로 둬서 common 코드는 바꾸지 않았다
- 다른 기능 코드는 읽기만 한다: `apikey.domain.ApiKey`(`isUsable`), `ApiKeyGenerator.hash`, `apiapplication.domain.ApiApplication`(JPQL 조인)
- 테스트: `src/test/java/com/datagate/openapi/` (`domain/OpenApiPrincipalTest`, `domain/RowCursorTest`, `api/OpenApiAuthIntegrationTest`, `api/OpenApiRowsIntegrationTest`, `api/RowQueryParamsTest`, `infra/JsonValueComparisonLearningTest`, `support/OpenApiFixture`, `support/JdbcStatementCounter`)

## 주의사항

- **FR-09(rate-limit)에서 바꾼 것** (PR [#43](https://github.com/yuseon7667/dataGate/pull/43), 12/22 머지, 사용자 허락): `OpenApiKeyLookup`이 신청 테넌트를 조인해 `t.plan`도 읽고, `OpenApiPrincipal`에 `plan`이 추가됐다. `OpenApiSecurityConfig`에 `RateLimitFilter`가 인증 필터 다음에 붙는다. 자세한 내용은 `rate-limit.md`

- API 키 원문은 로그·예외 메시지·toString에 남기지 않는다
- Open API 경로에서는 TenantContext가 비어 있다 = 테넌트 필터가 꺼져 있다. 엔티티 조회를 새로 넣을 때 범위(dataset_id)를 직접 건다
- 데이터 조회에는 경로의 ID가 아니라 `OpenApiPrincipal.datasetId`(키의 데이터셋)를 넘긴다
- Testcontainers MySQL의 `NOW()`는 UTC, 앱(JVM)은 KST다. 시각 경계 테스트는 SQL `NOW()` 대신 Java `LocalDateTime`을 파라미터로 넣는다
- `ApiKeyAuthenticationFilter`, `OpenApiSecurityConfig`의 필터는 `@Component`로 만들지 않는다 (서블릿 필터로 중복 등록됨)
- data_row 필터 비교에서 `COLLATE utf8mb4_0900_bin`을 빼지 않는다. 빼면 뒤 공백이 무시된다 (학습 테스트로 고정)
- 행 조회 서비스에서 데이터셋 버전과 행은 같은 readOnly 트랜잭션에서 읽는다. 트랜잭션을 나누면 페이지에 두 버전이 섞일 수 있다
- 성능: 필터가 있으면 데이터셋 행을 앞에서부터 훑으며 JSON을 비교한다. 조건에 맞는 행이 드물면 끝까지 읽는다. NFR-03 측정(12/30)에서 10만 행 기준 VU 5에 p95 591ms
