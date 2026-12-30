# 데이터셋 (FR-04·FR-05·NFR-02 완료, 단건 조회(FR-03) 완료)

- 기준일: 2026-12-17 (main `4fc35e8`, 단건 조회 PR #28 머지 후)
- 관련 PR: [#17](https://github.com/yuseon7667/dataGate/pull/17) 엔티티·생성 API, [#19](https://github.com/yuseon7667/dataGate/pull/19) CSV 업로드, [#20](https://github.com/yuseon7667/dataGate/pull/20) 상태 전이, [#25](https://github.com/yuseon7667/dataGate/pull/25) 목록·N+1, [#28](https://github.com/yuseon7667/dataGate/pull/28) 단건 조회 — 모두 머지됨
- 이슈: [#4](https://github.com/yuseon7667/dataGate/issues/4) [FR-04], [#5](https://github.com/yuseon7667/dataGate/issues/5) [FR-05] 닫힘. NFR-02는 GitHub 이슈 없이 진행 (PR #25)
- 일정: CSV 업로드가 5일 늦어(12/12 → 12/17) FR-05(12/13)도 12/17에 했다. 목록·N+1(12/14~15)은 FR-03 테넌트 필터 뒤로 미뤄 12/17에 구현했다 (아래 결정사항)

## 목표

테넌트가 데이터셋을 만들고 CSV를 올리면 헤더와 타입을 자동으로 추출해 컬럼 메타데이터(`dataset_column`)와 데이터 행(`data_row`)으로 적재한다. FR-04 완료 기준은 **10만 행 적재 성공**이다(Notion ③ 총 요구사항). 상태 전이(FR-05), 목록 조회와 N+1(NFR-02)이 이 위에 올라간다.

## 완료된 것

### 스키마
- V3 (Notion ERD 3-3·3-4)
  - `dataset`: id, tenant_id(FK), name(200), status(기본 DRAFT), dataset_version(기본 1), lock_version(기본 0), row_count(기본 0), created_at, updated_at. UNIQUE `uk_dataset_tenant_name (tenant_id, name)`
  - `dataset_column`: id, dataset_id(FK), source_name(200), std_name(200), data_type(50), ordinal_position, created_at. UNIQUE `(dataset_id, source_name)`, UNIQUE `(dataset_id, std_name)`
- V4 (ERD 3-5): `data_row`: PK `(dataset_id, row_no)`, payload JSON NOT NULL, dataset FK. JPA 엔티티 없음 (JdbcTemplate 전용)

### 도메인
- `Dataset`
  - 생성하면 DRAFT, 업무 버전 1, 행 수 0
  - 이름: 앞뒤 공백만 제거, 대소문자는 입력 그대로, 200자 이하 (`normalizeName`)
  - `@Version lockVersion` (업무 버전 `datasetVersion`과 분리)
  - `DatasetColumn`과 양방향 `@OneToMany(cascade = ALL, orphanRemoval = true)`, `@OrderBy("ordinalPosition")`
  - `addColumn(...)`이 양쪽 연관관계를 함께 맞춘다. `getColumns()`는 수정 불가 목록, `clearColumns()`로 전체 삭제
  - `completeLoad(rowCount)`: 행 수 기록. 기존 행 수 > 0(재적재)이면 `datasetVersion` +1. 0행 이하는 예외
- `DatasetColumn`: 생성은 `Dataset.addColumn`으로만. std_name은 `^[a-z][a-z0-9_]*$`, ordinal_position 1 이상, created_at만 Auditing
- `DatasetStatus`: DRAFT / PUBLISHED / DEPRECATED. 허용 전이는 `canTransitionTo`에만 정의 (DRAFT→PUBLISHED, PUBLISHED→DEPRECATED. 나머지 7개 조합 거부)
- 상태 전이 (FR-05): `Dataset.publish()`(DRAFT이고 행 수 ≥ 1), `deprecate()`(PUBLISHED), `ensureLoadable()`(DEPRECATED면 거부). 위반은 `common/error/InvalidStateException`(409 `INVALID_STATE`)
- `ColumnDataType`: STRING / INTEGER / DECIMAL / BOOLEAN / DATE / DATETIME
- `ColumnTypeInferrer`: 값을 저장하지 않고 후보 타입을 좁힌다. 우선순위 BOOLEAN → INTEGER → DECIMAL → DATE → DATETIME, 없으면 STRING
  - 빈 값 제외(전부 비면 STRING), BOOLEAN은 true/false만(대소문자 무시), 0으로 시작하는 여러 자리 정수부(007)는 숫자 아님, INTEGER는 long 범위
  - DATE `yyyy-MM-dd`, DATETIME `yyyy-MM-dd HH:mm:ss` / `yyyy-MM-ddTHH:mm:ss`, STRICT(2/30 거부). DATE와 DATETIME 섞이면 STRING
- `StdNameConverter`: 헤더 → std_name
  - 어간: 소문자, 영문·숫자 외는 `_`. 영문이 없으면 `col_{순번}`, 숫자로 시작하면 `col_` 접두
  - 접미사: 타입 DATE/DATETIME → `_dt`(우선), 헤더가 code/코드로 끝나면 `_cd`, name/명/이름으로 끝나면 `_nm`. `_code`/`_name`/`_date` 등은 접미사로 바꿈(station_code → station_cd)
  - 중복은 접미사 앞에 `_2`, `_3` (station_nm, station_2_nm). 200자 넘으면 예외

### API
| 메서드 | 경로 | 권한 | 응답 |
| --- | --- | --- | --- |
| POST | `/api/datasets` | OWNER, ADMIN | 201 `{datasetId, name, status, datasetVersion}` |
| POST | `/api/datasets/{id}/upload` (multipart `file`) | OWNER, ADMIN | 200 `{datasetId, datasetVersion, rowCount, columns[{ordinalPosition, sourceName, stdName, dataType}], elapsedMs}` |
| POST | `/api/datasets/{id}/publish` | OWNER, ADMIN | 200 `{datasetId, status, datasetVersion}` |
| POST | `/api/datasets/{id}/deprecate` | OWNER, ADMIN | 200 `{datasetId, status, datasetVersion}` |
| GET | `/api/datasets?page=0&size=20` | OWNER, ADMIN, VIEWER | 200 `{content[{datasetId, name, status, datasetVersion, rowCount, createdAt, updatedAt, columns[{ordinalPosition, stdName, dataType}]}], page, size, totalElements, totalPages, hasNext}` |
| GET | `/api/datasets/{id}` | OWNER, ADMIN, VIEWER | 200 `{datasetId, name, status, datasetVersion, rowCount, createdAt, updatedAt, columns[{ordinalPosition, sourceName, stdName, dataType}]}` |

- 목록 (NFR-02): 정렬은 `id DESC`(최근 생성 순) 고정, `sort` 파라미터 없음. page 0 이상, size 1~100(`DatasetService.MAX_PAGE_SIZE`), 범위 밖 400(`INVALID_INPUT`). 401. 테넌트는 필터로만 거른다(쿼리에 tenantId 조건 없음)
- 단건 조회 (FR-03): `DatasetService.get` → `getOwned`(필터 기반). 다른 테넌트·없는 ID는 같은 404(`NOT_FOUND`, 본문 동일), 401. 목록과 달리 컬럼에 원본 헤더 `sourceName`을 준다. 쿼리 2개(데이터셋 + 컬럼). id에 숫자가 아닌 값은 Spring 기본 400(본문이 `ErrorResponse` 형식 아님, common 수정이 필요해 범위 밖)

- 생성: 요청 `{name}`. 테넌트는 토큰의 `tenantId`에서만. VIEWER 403, 토큰 없음·위조 401, 같은 테넌트 이름 중복(대소문자 무시) 409, 빈 이름·201자 이상 400
- 공개·폐기: VIEWER 403, 401, 다른 테넌트·없는 데이터셋 404, 허용 안 된 전이·0행 공개 409(`INVALID_STATE`), 동시 수정 409(`CONFLICT`, @Version)
- 업로드: VIEWER 403, 401, 다른 테넌트·없는 데이터셋 404(`NOT_FOUND`), DEPRECATED 409(`INVALID_STATE`), CSV 오류 400(`INVALID_CSV`, 몇 번째 행인지 메시지에 포함), file 파트 누락 400(`INVALID_INPUT`), 50MB 초과 413(`FILE_TOO_LARGE`), 동시 수정 409(`CONFLICT`)

### 업로드 처리 흐름 (`DatasetUploadService`, 한 트랜잭션)
1. `DatasetService.getOwned`(TenantContext 확인 → 테넌트 필터 기반 `findVisibleById`, FR-03)로 조회 → `ensureLoadable()` (파일 읽기 전, DEPRECATED면 409)
2. 1차 읽기: UTF-8 엄격 디코딩, BOM 제거, 헤더 검증(빈 값, 200자, 대소문자 무시 중복), 행마다 값 개수 검증, 컬럼별 타입 판단. DB에 쓰지 않는다
3. std_name 변환 → `clearColumns` → `flush` → `addColumn` → `flush`
4. `DELETE FROM data_row WHERE dataset_id = ?`
5. 2차 읽기: `{std_name: 원본 문자열}` JSON(LinkedHashMap 순서 유지)을 `datagate.upload.batch-size`(기본 5,000)씩 `batchUpdate`
6. `completeLoad(rowCount)`
- 메모리는 행 수가 아니라 배치 크기에 비례한다 (두 번 다 한 줄씩 스트리밍)

### 목록 조회와 N+1 (NFR-02)
- `DatasetRepository.findVisible(Pageable)`: `@Query("select d from Dataset d")` + countQuery. 필터 기반, fetch join 없음
- `DatasetService.list(page, size)`: readOnly 트랜잭션, `TenantContext.require()`, 트랜잭션 안에서 `DatasetSummary`(application record)로 옮긴다 (OSIV 꺼짐 → 밖에서 컬럼 접근하면 LazyInitializationException)
- 컬럼은 전역 `default_batch_fetch_size: 100`으로 IN 한 번에 읽는다
- 쿼리 수 (Hibernate Statistics `prepareStatementCount`, README에 표)
  - 배치 끔: 2 + N (1개 → 3, 10 → 12, 50 → 52, 100 → 102)
  - 배치 100: **3 고정** (목록 + count + 컬럼 IN). 첫 페이지가 size 미만이면 count 생략으로 2, 빈 목록 1
- `application.yml`에 `hibernate.query.fail_on_pagination_over_collection_fetch: true` 추가 (메모리 페이징이면 예외. 12/17 승인)
- **발견**: Hibernate 7.4 + MySQL은 컬렉션 fetch join + 페이징을 메모리 페이징이 아니라 derived table(`from (select ... where tenant_id = ? and exists(...) order by id limit ?,?) join dataset_column`)로 DB에서 페이징한다. 필터 조건도 서브쿼리 안에 들어간다. 메모리 페이징은 derived table로 못 내릴 때(컬렉션 필드로 먼저 정렬 등)만 일어난다 (jar의 `AbstractSqmSelectionQuery.isPaginationPushedToDerivedTable`과 SQL 로그로 확인)

### 측정 (README "측정 수치"에 표 전체)
- 10만 행, 8컬럼, 8.7MB, 로컬 Docker Desktop + Testcontainers MySQL 8.4
- rewriteBatchedStatements 켬: 배치 500 약 5.7초, 1,000 약 4.1초, 5,000 약 1.9초 / 끔: 배치 크기 상관없이 약 38.7초
- 순방향·역방향 두 번 재서 실행 순서 효과가 아닌 것을 확인. 1차 읽기는 약 0.2초

### 테스트 (파라미터 테스트는 케이스 수로 셈)
- 단위: `DatasetTest` 21, `DatasetStatusTest` 9(3×3 전이 전체), `DatasetColumnTest` 19, `ColumnTypeInferrerTest` 23, `StdNameConverterTest` 23
- `DatasetRepositoryTest` 11: DB 기본값, 이름 UNIQUE(대소문자 무시), cascade 저장·정렬, orphanRemoval, 컬럼 UNIQUE 2종, `lock_version` 증가, FK
- `DataRowJdbcRepositoryTest` 6: 배치 적재, JSON·FK·PK 제약, 데이터셋별 삭제, **rewrite 적용 확인**(1,000행 → `Com_insert` 1~5)
- `DatasetUploadServiceTest` 16 (FR-03: TenantContext 없으면 실패 1개 추가, 호출은 `TenantContext.callAs`로 감쌈. PUBLISHED 재업로드 상태 유지·버전 +1, DEPRECATED 409 + 기존 데이터 유지 포함. @Transactional 없이 실제 커밋, batch-size 2): 타입·std_name·따옴표/쉼표/줄바꿈 값, 재업로드 교체·버전 증가, 값 개수 불일치 400 + 기존 데이터 유지, **적재 도중 실패 시 전체 롤백**, BOM, EUC-KR 400, 빈 파일·헤더만·빈 헤더·중복 헤더·깨진 따옴표 400, 헤더 200/201자, 다른 테넌트·없는 ID 404
  - flush 한 줄을 지우면 재업로드 테스트가 `Duplicate entry '1-대여소명'`으로 실패하는 것을 확인함
- `DatasetControllerTest` 21: 생성 7 + 업로드 6(OWNER/ADMIN 200, VIEWER 403, 401, 다른 테넌트 404, 빈 파일·파트 누락·형식 오류 400) + 상태 전이 8(OWNER/ADMIN 공개·폐기, VIEWER 403, 401, 다른 테넌트·없는 ID 404, 허용 안 된 전이 409, 0행 공개 409, DEPRECATED 업로드 409)
- 12/17 결함 주입 확인: 업로드 서비스의 `ensureLoadable()` 호출을 지우면 서비스·컨트롤러 테스트 2개가 실패
- `DatasetUploadSizeLimitTest` 1: 실제 서버(RANDOM_PORT), 한도를 1KB로 낮춰 한도 안 404 / 초과 413
- 성능: `perf/DatasetUploadPerfTest`, `DatasetUploadNoRewritePerfTest` (`@Tag("perf")`, `./gradlew perfTest`로만 실행)
- NFR-02 (12/17, 모두 @Transactional 없이 커밋 후 조회. 같은 영속성 컨텍스트에 엔티티가 남으면 컬럼 쿼리가 안 나가 쿼리 수가 적게 세어진다)
  - `application/DatasetListQueryCountTest` 11: 쿼리 3 고정(1·10·50·100개), count 생략 2, 빈 목록 1, 페이지 경계(21개/20씩), 다른 테넌트 제외, 컬럼 ordinal 순서·컬럼 없는 데이터셋, page/size 검증, TenantContext 없음
  - `application/DatasetListNPlusOneTest` 4: `default_batch_fetch_size=1` 컨텍스트에서 2 + N (컨텍스트·컨테이너가 하나 더 뜸)
  - `infra/DatasetListFetchStrategyTest` 4 [학습]: fetch join + 필터(B 컬럼 안 섞임, 쿼리 1), fetch join + 페이징 derived table SQL, 컬렉션 필드 정렬 + 페이징 → fail 설정 예외, `DatasetColumn` 직접 조회는 필터 없음
  - `api/DatasetListIsolationTest` 2 (MockMvc, 실제 토큰): A/B 각자 자기 것만·totalElements, B에만 있으면 A 빈 목록
  - `DatasetControllerTest` +9: 역할 3개 200·응답 구조, page/size 지정, 401, 400 3개, size 100 허용
  - 테스트 지원: `dataset/support/DatasetListFixture`(커밋·정리), `QueryCounter`(Statistics를 측정 중에만 켬)
  - 결함 주입: `Dataset`의 `@Filter` 삭제 → 11개 실패(쿼리 수 8, 격리 2, fetch join 1). 전역 배치 크기 삭제 → 4개 실패(10·50·100개, count 생략. 1개짜리는 2+1=3이라 구분 못 함)
- 단건 조회 (FR-03, 12/17)
  - `application/DatasetDetailServiceTest` 6: 쿼리 2 고정(컬럼 0·1·30개), 컬럼 순서·sourceName, 다른 테넌트·없는 ID 404, TenantContext 없음
  - `DatasetControllerTest` +5: 역할 3개 200·응답 구조, 컬럼 없는 DRAFT, 401·다른 테넌트 404·없는 ID 404
  - `DatasetListIsolationTest` +1: A가 B의 ID로 조회하면 404이고 없는 ID와 본문이 같음, B는 200 (대조군)
  - 결함 주입: `get`이 `getOwned` 대신 `findById`를 쓰면 4개 실패 (서비스 2, 격리 1, 컨트롤러 1)
- 전체 `./gradlew test` 312개 통과, JaCoCo 라인 97.0% (672/693)

## 남은 것

- [x] **배치 크기 EC2 재측정** (12/30, `scripts/ec2-perf.sh`): 500 3.9초, 1,000 3.7초, 5,000 3.7초로 차이가 편차 안이다. 5,000 유지. 로컬에서 컸던 차이는 Windows 앱과 Docker Desktop DB 사이의 왕복 비용이었다
- [ ] PUBLISHED 재업로드로 컬럼(std_name)이 바뀌면 Open API 이용자 스키마가 깨질 수 있다. FR-08 때 정책 검토 (컬럼 변경 거부 / 버전별 스키마 등)
  - FR-08(12/21): 정책은 **보류** (사용자 결정). 커서에 datasetVersion을 넣어 재업로드 뒤 다음 페이지는 409 `CURSOR_EXPIRED`로 막는 것까지만 했다 (open-api.md 결정 9·B-E). 검토할 내용은 아래 "보류: PUBLISHED 재업로드 정책"
- [x] 데이터셋 목록 API + N+1 재현·해결 (NFR-02) — 12/17 PR #25 머지 (`f852718`)
  - [ ] (선택) local 프로필 + p6spy 로그로 실제 요청의 전후 SQL을 한 번 보고 README에 붙이기 (계획에 있었지만 아직 안 함)
- [x] 단건 조회 API `GET /api/datasets/{id}` (FR-03) — 12/17 PR #28 머지 (`4fc35e8`)
- [ ] `@Version` 실제 경쟁(동시 수정) 테스트: 동시 업로드·동시 공개 포함. 지금은 409 처리기만 있다
- [x] ~~테넌트 필터(FR-03) 적용 후 `findByIdAndTenantId` → 필터 기반으로 바꿀지 검토~~ → 12/17 `findVisibleById`(JPQL, 필터 기반)로 교체. 자세한 내용은 `tenant-isolation.md`

## 보류: PUBLISHED 재업로드 정책 (12/21 FR-08 때 정리)

정하지 않고 넘긴 문제다. 다시 다룰 때 아래를 먼저 읽는다.

### 지금 동작
- 업로드는 DRAFT·PUBLISHED 모두 허용한다. PUBLISHED 재업로드도 상태는 그대로이고 `datasetVersion`이 +1 된다
- 컬럼과 행을 **전부 교체**한다 (`clearColumns` → `DELETE FROM data_row` → 다시 적재). 이전 버전의 컬럼과 행은 남지 않는다
- row_no는 새 파일 기준으로 1부터 다시 매긴다. 같은 row_no라도 버전이 다르면 다른 행이다
- 한 트랜잭션이라, 적재 중에 Open API로 읽는 쪽(REPEATABLE READ, 잠그지 않는 읽기)은 커밋 전까지 이전 버전을 그대로 본다. 반쯤 적재된 상태는 보이지 않는다
- Open API(FR-08)는 호출할 때마다 현재 컬럼과 행을 읽는다. 승인·API 키는 재업로드와 관계없이 그대로 유효하다
- FR-08이 막는 것은 **페이지 넘기는 사이 버전이 바뀌는 경우**뿐이다. 커서 버전이 다르면 409 `CURSOR_EXPIRED`를 주고 처음부터 다시 조회하게 한다

### 이용자에게 생기는 문제
- **필터가 깨진다**: 쓰던 std_name이 없어지면 `filter.{이름}`이 400("데이터셋에 없는 컬럼")이 된다. 이용자 코드가 갑자기 실패한다
- **응답 모양이 바뀐다**: `values`의 키가 추가·삭제·이름 변경되고 순서도 바뀐다. 메타 조회의 `dataType`도 바뀔 수 있다
- **전체 수집이 끝나지 않을 수 있다**: 큰 데이터셋을 페이지로 끝까지 받는 도중에 재업로드되면 409로 처음부터 다시 해야 한다. 재업로드가 잦으면 끝까지 못 받는다
- **알 방법이 없다**: 변경 알림은 없다. 이용자가 아는 신호는 `datasetVersion` 값이 바뀌는 것뿐이다
- 승인할 때 본 스키마와 다른 데이터가 나간다. 활용 신청 승인은 데이터셋 단위이고 스키마 단위가 아니다

### 헤더를 안 바꿔도 std_name이 바뀌는 경우 (주의)
std_name은 헤더만이 아니라 **추론된 타입과 컬럼 위치**에도 의존한다 (`StdNameConverter`, `ColumnTypeInferrer`). 그래서 "헤더가 같으면 같은 스키마"라고 볼 수 없다.
- **타입에 따른 `_dt` 접미사**: DATE·DATETIME이면 `_dt`가 붙는다. 같은 헤더라도 새 파일에 날짜 형식이 아닌 값이 하나 섞이면 STRING이 되어 `_dt`가 빠진다 (예: 헤더 `reg_date` → `reg_dt`였다가 `reg_date`, 헤더 `reg` → `reg_dt`였다가 `reg`). `_date`로 끝나는 헤더도 타입이 날짜일 때만 `_dt`로 바뀐다
- **DATE와 DATETIME이 섞이면 STRING**이다. 이때도 `_dt`가 빠진다
- **값이 모두 빈 컬럼은 STRING**이다. 이전 파일에서 INTEGER였던 컬럼이 이번에 비어 있으면 타입이 바뀐다
- **`007` 같은 앞자리 0 값**이 하나 들어오면 INTEGER → STRING이 된다 (std_name은 그대로, dataType만 바뀜)
- **한글 헤더는 위치 번호로 이름이 정해진다** (`col_{순번}`). 앞에 컬럼 하나가 끼면 뒤 한글 컬럼의 std_name이 모두 밀린다. 다른 이름으로 바뀌는 게 아니라 **다른 컬럼의 이름을 가져가는** 경우도 생긴다 (이전 `col_2`가 이번엔 다른 데이터)
- **중복 이름 번호(`_2`, `_3`)는 순서대로** 붙는다. 컬럼 순서가 바뀌면 어느 쪽이 `_2`가 되는지 바뀐다

### 선택지
| 안 | 내용 | 장점 | 비용·위험 |
| --- | --- | --- | --- |
| A. 컬럼 변경 거부 | PUBLISHED 재업로드에서 std_name 목록(순서 포함)이 이전과 다르면 409. 바꾸려면 새 데이터셋을 만든다 | 가장 단순하다. 이용자 스키마가 깨지지 않는다 | 위 "주의" 때문에 의도하지 않은 거부가 생긴다(날짜 값 하나로 `_dt`가 빠지는 등). dataType 변경까지 막을지 정해야 한다 |
| B. 추가만 허용 | 기존 컬럼(std_name·순서)은 그대로 두고 뒤에 붙는 컬럼만 허용 | 하위 호환을 지키며 확장할 수 있다 | 비교 규칙이 A보다 복잡하다. 한글 `col_{순번}` 문제는 그대로 |
| C. 이전 스키마에 맞춰 적재 | PUBLISHED 재업로드는 헤더(source_name)로 기존 컬럼에 매칭하고 std_name·타입을 다시 추론하지 않는다. 값이 기존 타입에 안 맞으면 400 | 이름이 흔들리는 문제를 근본적으로 없앤다 | 업로드 흐름이 DRAFT/PUBLISHED로 갈린다. 타입 검증이 "추론"에서 "검사"로 바뀐다 |
| D. 버전별 보관 | `data_row`·`dataset_column`에 버전을 넣어 이전 버전을 남기고, 이용자가 버전을 골라 조회 | 커서가 만료되지 않는다. 이용자가 원할 때 옮겨 간다 | 저장 공간이 버전 수만큼 늘고 PK·마이그레이션·정리 배치가 필요하다. 1개월 차 범위로는 크다 |
| E. 지금처럼 허용 | 문서로만 알리고 `datasetVersion`으로 이용자가 감지 | 비용 없음 | 위 문제가 그대로 남는다 |

- A나 C를 하면 dataset 기능 코드(`DatasetUploadService`, 필요하면 `StdNameConverter`)를 바꾼다. Open API 쪽은 바꿀 게 거의 없다
- 무엇을 "스키마 변경"으로 볼지 먼저 정한다: std_name 집합 / 순서 / dataType / source_name만 바뀐 경우

### 다시 다룰 때 같이 볼 것
- **FR-11 export(대용량 다운로드)**: 50만 행을 여러 트랜잭션으로 나눠 읽으면 중간에 재업로드될 때 두 버전이 섞인다. 한 트랜잭션으로 읽거나, 묶음마다 `datasetVersion`을 확인해 바뀌면 작업을 실패시킨다. 이 정책과 상관없이 FR-11에서 처리해야 한다
- **긴 적재 트랜잭션**: 10만 행 DELETE + INSERT가 한 트랜잭션이라 그동안 undo 로그가 쌓이고 이전 행이 잠긴다. 읽기는 막히지 않지만 같은 데이터셋 동시 업로드는 `@Version` 409로 끝난다 (실제 경쟁 테스트는 위 "남은 것"에 있음)
- **이용자 알림**: 정책을 바꾸지 않더라도 메타 응답의 `datasetVersion` 말고 변경 시각(`updatedAt`)을 Open API 메타에 넣을지
- 테스트: 정책을 정하면 "같은 헤더인데 날짜 값 하나로 `_dt`가 빠지는 파일", "한글 헤더 앞에 컬럼이 끼는 파일"을 재업로드 경계 케이스로 넣는다. FR-08 쪽 기존 테스트는 `OpenApiRowsIntegrationTest`의 재업로드 409 케이스

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/11 | 이번에는 생성 API만, 컬럼은 CSV 업로드 때 헤더에서 만든다 | 기획에 "헤더·타입 자동 추출" |
| 12/11 | 생성 권한은 OWNER·ADMIN, VIEWER는 403 | FR-02 방식 재사용 |
| 12/11 | 이름 중복: 앞뒤 공백 제거, 대소문자 무시(DB collation 기준), 저장은 입력 대소문자 그대로 | ERD 7장에서 "정해야 한다"고 남긴 항목. 화면에 보이는 이름이라 대소문자 유지 |
| 12/11 | 이름 길이 검증은 DTO가 아니라 `Dataset.normalizeName`에서만 | DTO `@Size`는 공백 제거 전 길이로 세서 저장 가능한 이름을 거부할 수 있다 |
| 12/11 | 컬럼 타입은 enum 6종 | CSV 타입 판단 결과를 고정된 집합으로 |
| 12/11 | Dataset ↔ DatasetColumn 양방향 + cascade·orphanRemoval | 컬럼은 데이터셋과 생명주기가 같고, N+1 재현에 컬렉션이 필요 |
| 12/17 | CSV 파서는 Apache Commons CSV 1.14.1 | 따옴표 안 쉼표·줄바꿈·`""` 처리, 스트리밍. Boot 의존성 관리에 없어 버전 직접 지정 |
| 12/17 | `rewriteBatchedStatements=true`를 URL이 아니라 `spring.datasource.hikari.data-source-properties`에 | local·prod·Testcontainers에 한 곳에서 적용. 끄면 10만 행 약 39초, 켜면 약 4초 |
| 12/17 | 파일을 두 번 읽는다 (1차 검증·타입, 2차 적재) | payload 키가 std_name이고 `_dt`는 타입을 알아야 붙는다. 한 번에 하려면 전체를 메모리에 올려야 함. 1차 읽기는 0.2초 |
| 12/17 | payload 값은 원본 문자열 그대로, 키는 std_name | 1차·2차 결과가 같은 값을 쓰고, 타입 변환은 조회 시점에. Open API 응답 키가 std_name |
| 12/17 | 업로드 전체를 한 트랜잭션, 잘못된 행이 하나라도 있으면 전체 400 | 부분 적재 상태를 만들지 않는다. 오류 행 건너뛰기·리포트는 범위 밖 |
| 12/17 | 재업로드는 컬럼·행 전부 교체, 재적재일 때만 `datasetVersion` +1 | "데이터 교체 시 업무 버전 증가" 설계. 0행 적재 금지라 "행 수 > 0 = 적재된 적 있음" |
| 12/17 | 업로드 권한 OWNER·ADMIN, 다른 테넌트 데이터셋은 404 | 생성과 같은 권한. 다른 테넌트에 데이터셋이 있다는 사실을 숨긴다 |
| 12/17 | UTF-8만, BOM 제거. EUC-KR은 400 | 범위 축소. 공공데이터 EUC-KR 대응은 나중 |
| 12/17 | 헤더 중복은 대소문자 무시로 검사 | `source_name` UNIQUE가 `_ci` collation이라 DB에서 409로 터지기 전에 400으로 알려 준다 |
| 12/17 | 업로드 한도 50MB, 넘으면 413 | Spring 기본 1MB로는 10만 행 CSV를 못 받는다 |
| 12/17 | 성능 테스트는 `@Tag("perf")`로 기본 `test`에서 제외, `perfTest` 태스크 | 약 5분 걸린다 |
| 12/17 | 배치 크기 기본값 5,000 (처음 1,000) | 로컬 측정 4.1초 → 1.9초. 5,000행 배치는 약 0.75MB라 MySQL 패킷 한도(64MB)보다 훨씬 작다. EC2에서 다시 확인 |
| 12/17 | 표준용어 사전(한글 → 영문)은 범위 밖, 한글 헤더는 `col_{순번}` + 접미사 | 한계: "설명"처럼 "명"으로 끝나면 `_nm`이 붙는다 |
| 12/17 | 전이는 DRAFT→PUBLISHED, PUBLISHED→DEPRECATED만. 건너뛰기·되돌리기·같은 상태 전이는 예외 | FR-05 기준 문장 그대로. 안 쓰는 DRAFT는 나중에 삭제로 처리 |
| 12/17 | 행 수 0이면 공개 거부 | 빈 데이터셋을 Open API로 공개할 의미가 없다 |
| 12/17 | 업로드는 DRAFT·PUBLISHED 허용, DEPRECATED 거부. PUBLISHED 재업로드는 상태 유지 + 업무 버전 +1 | "데이터 교체 시 업무 버전 증가"는 공개 데이터 교체에서 의미가 있다 |
| 12/17 | 상태 위반은 새 `InvalidStateException`(409 `INVALID_STATE`, common/error) | IllegalStateException 일괄 409는 프레임워크 예외까지 409가 된다. FR-06에서 재사용 (common 추가는 승인받음) |
| 12/17 | API는 `POST /{id}/publish`, `/deprecate` 동작별 엔드포인트 | 도메인 메서드와 1:1. 범용 `PATCH {status}`는 임의 전이 요청을 받게 된다 |
| 12/17 | 목록 API·N+1(NFR-02)보다 테넌트 필터(FR-03)를 먼저 한다 (일정 순서 변경) | 목록을 처음부터 필터 기반으로 만들어 필터 우회 쿼리를 늘리지 않는다. FR-06 api_application도 필터가 필요. 12/16(Testcontainers)이 이미 끝나 있어 실제 지연은 약 2일, 12/31 버퍼로 흡수 |

| 12/17 | 목록 권한 OWNER·ADMIN·VIEWER, 응답에 컬럼 목록(ordinalPosition, stdName, dataType) 포함, 테넌트 정보는 넣지 않음 | 조회는 읽기 권한. 카탈로그에 컬럼 구성이 필요하고, 컬렉션을 써야 N+1이 생긴다. 테넌트(LAZY)를 넣으면 N+1이 하나 더 생긴다 |
| 12/17 | 정렬 `id DESC` 고정, offset 페이징(`page`·`size` 파라미터, Pageable 리졸버 안 씀), size 최대 100, 응답은 직접 만든 DTO | 임의 sort를 막는다. 테넌트당 데이터셋은 수십~수백 개. 커서는 FR-08 data_row에서. 최대 크기를 배치 크기와 맞춰 쿼리 수 고정. PageImpl 직렬화는 구조가 불안정 |
| 12/17 | N+1 해결은 전역 `default_batch_fetch_size`(100), fetch join·QueryDSL 프로젝션은 안 씀 | 페이징이 DB에서 되고 코드가 가장 단순하다. fetch join은 inner join이라 컬럼 없는 DRAFT가 빠지고, 조건에 따라 메모리 페이징이 된다. QueryDSL은 `JPAQueryFactory` 설정이 필요하고 필터 안 걸리는 컬럼 쿼리를 손으로 써야 한다 |
| 12/17 | `fail_on_pagination_over_collection_fetch: true` (application.yml) | 메모리 페이징을 경고가 아니라 예외로 드러낸다 |
| 12/17 | 쿼리 수는 Hibernate Statistics(런타임에 켬)로 센다. 새 라이브러리 없음 | 설정·의존성 변경 없이 테스트에서 숫자를 assert할 수 있다. 전역 카운터라 병렬 테스트를 켜면 다시 검토 |
| 12/17 | N+1 재현은 `default_batch_fetch_size=1` 별도 컨텍스트 테스트로 상설화 | 설정 파일을 잠깐 바꿨다 되돌리는 대신 "전" 수치를 코드에 남긴다 |
| 12/17 | 단건 조회는 별도 PR | NFR-02 PR은 N+1 전후 수치 하나에 집중 |
| 12/17 | 단건 조회는 VIEWER 포함, 컬럼에 `sourceName`(원본 헤더)도 준다. 커밋 ID는 FR-03 | 상세 화면에는 원본 헤더 → 표준명 대응이 필요하고, 목록은 가볍게 둔다. FR-03 완료 기준("다른 테넌트 데이터 조회 시 404")을 그대로 보여 주는 API |

## 관련 파일 / 테이블

- 테이블: `dataset`, `dataset_column` (V3), `data_row` (V4)
- `src/main/resources/db/migration/V3__create_dataset_and_column.sql`, `V4__create_data_row.sql`
- `src/main/java/com/datagate/dataset/domain/` (`Dataset`, `DatasetColumn`, `DatasetStatus`, `ColumnDataType`, `ColumnTypeInferrer`, `StdNameConverter`)
- `src/main/java/com/datagate/dataset/infra/` (`DatasetRepository`: `existsByTenantIdAndName`, `findVisibleById`(FR-03) / `DataRowJdbcRepository`)
- `src/main/java/com/datagate/dataset/application/` (`DatasetService`, `DatasetUploadService`, `DatasetUploadResult`, `CsvInput`)
- `src/main/java/com/datagate/dataset/api/DatasetController.java`, `api/dto/` (`DatasetCreateRequest`, `DatasetCreateResponse`, `DatasetUploadResponse`)
- 다른 기능 파일을 승인받고 수정함 (12/17): `build.gradle`(commons-csv, perfTest), `application.yml`(multipart 50MB, rewrite, `datagate.upload.batch-size`), `common/error/GlobalExceptionHandler`(413, 409, multipart 400), `common/error/InvalidStateException`(새 파일, FR-05)
- `api/dto/DatasetStatusResponse` (FR-05), 테스트 `dataset/domain/DatasetStatusTest`
- NFR-02: `application/DatasetSummary`, `api/dto/DatasetListResponse`, `DatasetRepository.findVisible`, `DatasetService.list`, `DatasetController.list`. 다른 기능 파일: `application.yml`(`fail_on_pagination_over_collection_fetch`, 승인받음). 테스트 `dataset/support/*`, `DatasetListQueryCountTest`, `DatasetListNPlusOneTest`, `DatasetListFetchStrategyTest`, `DatasetListIsolationTest`
- FR-03 단건 조회: `DatasetService.get`, `DatasetController.get`, `api/dto/DatasetDetailResponse`, `DatasetSummary.Column.sourceName` 추가. 테스트 `DatasetDetailServiceTest`, `DatasetControllerTest`, `DatasetListIsolationTest`
- 테스트: `dataset/domain/*Test`, `dataset/infra/DatasetRepositoryTest`, `DataRowJdbcRepositoryTest`, `dataset/application/DatasetUploadServiceTest`, `dataset/api/DatasetControllerTest`, `DatasetUploadSizeLimitTest`, `dataset/perf/*`

## 주의사항

- 테넌트 필터(FR-03)가 적용됐다 (`tenant-isolation.md`). Dataset 단건 조회는 `DatasetService.getOwned`를 쓴다. `findById`는 필터가 걸리지 않으므로 쓰지 않는다. 업로드·공개·폐기 서비스는 `tenantId` 인자 없이 TenantContext로 동작하고, 서비스를 직접 부르는 테스트는 `TenantContext.callAs`로 감싼다. `DataRowJdbcRepository`는 JPA가 아니라서 필터가 걸리지 않는다. `getOwned`로 소유를 확인한 id만 넘긴다
- `datasetVersion`(업무 버전)과 `lockVersion`(JPA 낙관적 락)을 섞지 않는다. 데이터 교체 시 올리는 것은 `datasetVersion`이고, `completeLoad`만 올린다
- 상태(`status`)는 setter로 바꾸지 않는다. `publish()`·`deprecate()`로만 바꾸고, 허용 전이 표는 `DatasetStatus.canTransitionTo` 한곳에만 둔다
- 업로드 서비스의 `ensureLoadable()`은 파일을 읽고 기존 행을 지우기 전에 불러야 한다
- 컬럼은 `Dataset.addColumn`으로만 만든다. `getColumns()`는 수정 불가 목록이다
- `clearColumns()`와 `addColumn()` 사이의 `em.flush()`를 지우지 않는다. 지우면 Hibernate가 INSERT를 DELETE보다 먼저 실행해 UNIQUE에 걸린다 (`DatasetUploadServiceTest.reuploadReplaces`가 잡는다)
- 업로드 서비스 테스트는 @Transactional이 없다(실제 커밋·롤백 확인용). 새 테스트를 추가하면 `@AfterEach` 정리에 맞춰 데이터를 만든다
- 413은 MockMvc로 재현되지 않는다. 한도 관련 테스트는 `DatasetUploadSizeLimitTest`(RANDOM_PORT)에 둔다
- 성능 측정 숫자는 로컬과 EC2 값이 README에 따로 있다. 로컬 `perfTest`는 앱이 Windows, DB가 Docker Desktop이라 왕복 비용이 실제보다 크게 나온다
- 이름 길이 검증은 `Dataset.normalizeName`에만 둔다. DTO에 `@Size`를 추가하지 않는다
- 이름 중복은 DB collation(`utf8mb4_unicode_ci`)이 대소문자를 무시해서 판단한다. 앱에서 따로 소문자로 바꿔 비교하지 않는다 (헤더 중복 검사는 예외. 위 결정사항 참고)
- `default_batch_fetch_size: 100` 때문에 N+1이 그대로는 안 보인다. 재현은 `DatasetListNPlusOneTest`처럼 별도 컨텍스트에서 1로 낮춘다
- 목록 size 최댓값(100)을 `default_batch_fetch_size`보다 크게 올리면 컬럼 IN 쿼리가 여러 번 나간다. 둘을 같이 바꾼다
- 쿼리 수 테스트는 @Transactional을 걸지 않는다. 데이터를 만든 영속성 컨텍스트에서 조회하면 컬럼 쿼리가 안 나가 실제보다 적게 센다
- 목록 응답에 테넌트 등 다른 LAZY 연관을 추가하면 새 N+1이 생긴다. 추가할 때 `DatasetListQueryCountTest` 기대값이 그대로인지 본다
- 목록 쿼리에도 tenantId 조건을 직접 걸지 않는다. 걸면 필터가 고장 나도 격리 테스트가 통과한다
