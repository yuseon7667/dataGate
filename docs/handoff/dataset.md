# 데이터셋 (FR-04 진행 중)

- 기준일: 2026-12-11 (main `23e0e5a`)
- 관련 PR: [#17](https://github.com/yuseon7667/dataGate/pull/17) 데이터셋·컬럼 엔티티와 데이터셋 생성 API
- 이슈: [#4](https://github.com/yuseon7667/dataGate/issues/4) [FR-04] 데이터셋 생성·CSV 업로드 — **열려 있음** (완료 기준인 10만 행 적재 전)
- 일정: 1주차 12/11 완료, 12/12 · 12/13 남음

## 목표

테넌트가 데이터셋을 만들고 CSV를 올리면 헤더와 타입을 자동으로 추출해 컬럼 메타데이터(`dataset_column`)와 데이터 행(`data_row`)으로 적재한다. FR-04 완료 기준은 **10만 행 적재 성공**이다(Notion ③ 총 요구사항). 상태 전이(FR-05), 목록 조회와 N+1(NFR-02)이 이 위에 올라간다.

## 완료된 것

### 스키마 (V3, Notion ERD 3-3·3-4)
- `dataset`: id, tenant_id(FK), name(200), status(기본 DRAFT), dataset_version(기본 1), lock_version(기본 0), row_count(기본 0), created_at, updated_at
  - UNIQUE `uk_dataset_tenant_name (tenant_id, name)`
- `dataset_column`: id, dataset_id(FK), source_name(200), std_name(200), data_type(50), ordinal_position, created_at
  - UNIQUE `(dataset_id, source_name)`, UNIQUE `(dataset_id, std_name)`

### 도메인
- `Dataset`
  - 생성하면 DRAFT, 업무 버전 1, 행 수 0
  - 이름: 앞뒤 공백만 제거, 대소문자는 입력 그대로, 200자 이하 (`normalizeName`)
  - `@Version lockVersion` (업무 버전 `datasetVersion`과 분리)
  - `DatasetColumn`과 양방향 `@OneToMany(cascade = ALL, orphanRemoval = true)`, `@OrderBy("ordinalPosition")`
  - `addColumn(...)`이 양쪽 연관관계를 함께 맞춘다. `getColumns()`는 수정 불가 목록, `clearColumns()`로 전체 삭제
- `DatasetColumn`: 생성은 `Dataset.addColumn`으로만. std_name은 `^[a-z][a-z0-9_]*$`, ordinal_position 1 이상, created_at만 Auditing
- `DatasetStatus`: DRAFT / PUBLISHED / DEPRECATED (전이 메서드는 아직 없음)
- `ColumnDataType`: STRING / INTEGER / DECIMAL / BOOLEAN / DATE / DATETIME

### API
| 메서드 | 경로 | 권한 | 응답 |
| --- | --- | --- | --- |
| POST | `/api/datasets` | OWNER, ADMIN | 201 `{datasetId, name, status, datasetVersion}` |

- 요청: `{name}`. 테넌트는 토큰의 `tenantId`에서만 가져온다
- VIEWER 403, 토큰 없음·위조 401, 같은 테넌트 이름 중복(대소문자 무시) 409, 빈 이름·201자 이상 400

### 테스트
- `DatasetTest` 9개, `DatasetColumnTest` 19개 (단위)
- `DatasetRepositoryTest` 11개: DB 기본값, 이름 UNIQUE(대소문자 무시), cascade 저장·정렬, orphanRemoval, 컬럼 UNIQUE 2종, `lock_version` 증가, FK
- `DatasetControllerTest` 7개: 실제 토큰으로 역할별 201/403, 401, 409, 다른 테넌트 같은 이름 허용, 이름 경계 400

## 남은 것

- [ ] **12/12 CSV 업로드 → 배치 적재 (FR-04 완료 기준)**
  - `data_row` 테이블 V4 (ERD 3-5: PK `(dataset_id, row_no)`, payload JSON)
  - CSV 헤더 → `source_name`, 표준 컬럼명 `std_name` 변환(`_cd` / `_nm` / `_dt` 접미사 규칙)
  - 값을 보고 `ColumnDataType` 판단
  - `JdbcTemplate.batchUpdate`로 적재, 10만 행 적재 시간 기록
  - 정할 것: 배치 크기, 측정 방법, 재업로드 시 기존 컬럼·행 처리(`clearColumns` 사용 여부), `row_count` 갱신 방식, 업로드 권한
- [ ] **12/13 상태 전이 도메인 메서드 (FR-05)**: DRAFT → PUBLISHED → DEPRECATED, 허용 안 된 전이는 예외, setter 금지 (CLAUDE.md)
- [ ] **12/14~15 데이터셋 목록 API + N+1 재현·해결 (NFR-02)**
  - `default_batch_fetch_size: 100`이 전역으로 켜져 있어 그대로는 N+1이 안 보인다. 재현할 때 잠깐 끄고 전후 쿼리 수를 측정
  - 목록 API가 테넌트 필터(12/17)보다 먼저다. tenantId 조건을 직접 걸고 주석·PR에 이유를 쓰거나, 필터를 앞당길지 12/13 회고 때 정한다
- [ ] 단건 조회 API: 테넌트 필터(FR-03) 이후
- [ ] `@Version` 실제 경쟁(동시 수정) 테스트: 상태 전이가 생긴 뒤

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/11 | 이번에는 생성 API만, 컬럼은 CSV 업로드 때 헤더에서 만든다 | 기획에 "헤더·타입 자동 추출" |
| 12/11 | 생성 권한은 OWNER·ADMIN, VIEWER는 403 | FR-02 방식 재사용 |
| 12/11 | 이름 중복: 앞뒤 공백 제거, 대소문자 무시(DB collation 기준), 저장은 입력 대소문자 그대로 | ERD 7장에서 "정해야 한다"고 남긴 항목. 화면에 보이는 이름이라 대소문자 유지 |
| 12/11 | 이름 길이 검증은 DTO가 아니라 `Dataset.normalizeName`에서만 | DTO `@Size`는 공백 제거 전 길이로 세서 저장 가능한 이름을 거부할 수 있다 |
| 12/11 | 컬럼 타입은 enum 6종 | CSV 타입 판단 결과를 고정된 집합으로 |
| 12/11 | std_name은 지금 형식(snake_case)만 검증, 접미사는 12/12 | 접미사는 헤더 변환 로직의 일부 |
| 12/11 | Dataset ↔ DatasetColumn 양방향 + cascade·orphanRemoval | 컬럼은 데이터셋과 생명주기가 같고, 12/14 N+1 재현에 컬렉션이 필요 |

## 관련 파일 / 테이블

- 테이블: `dataset`, `dataset_column` (V3). `data_row`는 CSV 적재 때 V4로 추가 예정
- `src/main/resources/db/migration/V3__create_dataset_and_column.sql`
- `src/main/java/com/datagate/dataset/domain/` (`Dataset`, `DatasetColumn`, `DatasetStatus`, `ColumnDataType`)
- `src/main/java/com/datagate/dataset/infra/DatasetRepository.java` (`existsByTenantIdAndName`)
- `src/main/java/com/datagate/dataset/application/DatasetService.java`
- `src/main/java/com/datagate/dataset/api/DatasetController.java`, `dataset/api/dto/DatasetCreateRequest.java`, `DatasetCreateResponse.java`
- 테스트: `dataset/domain/DatasetTest`, `DatasetColumnTest`, `dataset/infra/DatasetRepositoryTest`, `dataset/api/DatasetControllerTest`

## 주의사항

- 테넌트 필터(FR-03, 12/17)가 아직 없다. Dataset을 조회하는 API를 그 전에 만들면 tenantId 조건을 직접 걸고, 이유를 주석과 PR에 쓴다
- `datasetVersion`(업무 버전)과 `lockVersion`(JPA 낙관적 락)을 섞지 않는다. 데이터 교체 시 올리는 것은 `datasetVersion`이다
- 상태(`status`)는 setter로 바꾸지 않는다. FR-05에서 전이 도메인 메서드로만 바꾼다
- 컬럼은 `Dataset.addColumn`으로만 만든다. `getColumns()`는 수정 불가 목록이다
- `clearColumns()` 뒤에 같은 이름의 컬럼을 다시 추가하면, Hibernate가 flush할 때 INSERT를 DELETE보다 먼저 실행해서 `(dataset_id, source_name)` UNIQUE에 걸린다. 사이에 `flush()`가 필요하다 (재업로드 구현 시)
- 이름 길이 검증은 `Dataset.normalizeName`에만 둔다. DTO에 `@Size`를 추가하지 않는다 (결정사항 참고)
- 이름 중복은 DB collation(`utf8mb4_unicode_ci`)이 대소문자를 무시해서 판단한다. 앱에서 따로 소문자로 바꿔 비교하지 않는다
- `default_batch_fetch_size: 100` 때문에 N+1이 그대로는 안 보인다 (12/14 재현 시 주의)
