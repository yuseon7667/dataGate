# DataGate

멀티테넌트 데이터 Open API SaaS 백엔드. 고객사(테넌트)가 데이터셋을 올리면 Open API로 공개하고, API 키·사용량 제한·대용량 다운로드를 관리한다.

## 구성도

(작성 예정)

## 기술 스택

Java 21, Spring Boot 4.2, Gradle, Spring Security, Spring Data JPA, QueryDSL, MySQL 8.4, Flyway, Redis 7, Testcontainers, JaCoCo, springdoc-openapi, GitHub Actions

## 실행법

필요한 것: JDK 21, Docker

```bash
cp .env.example .env          # 값 채우기 (Windows: copy .env.example .env)
docker compose up -d          # 로컬 MySQL·Redis
./gradlew bootRun             # .env 값을 환경변수로 자동 주입 (build.gradle)
```

- IDE에서 메인 클래스를 바로 실행할 때는 `.env`가 자동으로 읽히지 않는다. 실행 설정에 환경변수를 넣거나 Gradle `bootRun`으로 실행한다.
- Windows에 MySQL을 직접 설치해 두었다면 3306 포트가 겹친다. 그 MySQL 서비스를 중지하거나 compose 포트를 바꾼다.

- Health: http://localhost:8080/actuator/health
- Swagger UI: http://localhost:8080/swagger-ui.html

## 테스트

```bash
./gradlew test                 # Docker 실행 중이어야 함 (Testcontainers)
./gradlew jacocoTestReport     # build/reports/jacoco/test/html
./gradlew perfTest             # 성능 측정(@Tag("perf"))만 실행. 기본 test에서는 빠진다
```

## 측정 수치

### CSV 10만 행 적재 (FR-04)

- 조건: 8컬럼 10만 행 CSV(8.7MB), `POST /api/datasets/{id}/upload`와 같은 서비스 경로(2회 스트리밍 읽기 → JdbcTemplate `batchUpdate`, 한 트랜잭션)
- 환경: 로컬 Windows 11 + Docker Desktop, Testcontainers MySQL 8.4. 측정일 2026-12-17
- 방법: `./gradlew perfTest`. 1만 행으로 예열한 뒤 배치 크기를 순방향(500→5,000)·역방향(5,000→500)으로 한 번씩 측정. 아래는 두 번의 평균

| rewriteBatchedStatements | 배치 크기 | 1차 읽기(검증·타입 판단) | 적재 | 전체 | 행/초 |
| --- | --- | --- | --- | --- | --- |
| false | 500 | 0.2s | 38.8s | 39.0s | 약 2,600 |
| false | 1,000 | 0.2s | 38.4s | 38.6s | 약 2,600 |
| false | 5,000 | 0.2s | 38.5s | 38.7s | 약 2,600 |
| **true** | 500 | 0.2s | 5.5s | 5.7s | 약 17,700 |
| **true** | 1,000 | 0.2s | 4.0s | 4.1s | 약 24,200 |
| **true** | **5,000 (현재 기본값)** | 0.2s | 1.7s | 1.9s | 약 53,500 |

- `rewriteBatchedStatements`가 꺼져 있으면 배치 크기와 상관없이 행마다 INSERT를 보내서 시간이 같다. 켜면 배치 하나가 여러 행짜리 INSERT 1문장이 된다 (1,000행 배치 → INSERT 1문장, `DataRowJdbcRepositoryTest`에서 확인)
- 켜고 나서는 배치가 클수록 빠르다(DB 왕복 수 200회 → 20회). 차이가 이만큼 큰 데에는 로컬 Docker Desktop의 네트워크 왕복 비용이 섞였을 수 있어, EC2에서 다시 잰다
- 1차 읽기(파일 전체 파싱 + 타입 판단)는 0.2초로, 파일을 두 번 읽는 비용은 적재 시간에 비해 작다

### 데이터셋 목록 N+1 (NFR-02)

- 조건: `GET /api/datasets`와 같은 서비스 경로(`DatasetService.list`), 데이터셋마다 컬럼 5개, 다음 페이지가 있는 첫 페이지
- 방법: Hibernate Statistics의 `prepareStatementCount`(Hibernate가 실행한 SQL 수). 테스트가 숫자를 assert로 고정한다. 측정일 2026-12-17
  - 전: `DatasetListNPlusOneTest` (이 클래스에서만 `default_batch_fetch_size=1`)
  - 후: `DatasetListQueryCountTest` (전역 `default_batch_fetch_size: 100`)

| 한 페이지 데이터셋 수 | 전: 배치 로딩 끔 | 후: 배치 크기 100 |
| --- | --- | --- |
| 1 | 3 | 3 |
| 10 | 12 | 3 |
| 50 | 52 | 3 |
| 100 | 102 | 3 |

- 전: 목록 1 + count 1 + 데이터셋마다 컬럼 1 = **2 + N**. 후: 목록 1 + count 1 + 컬럼 `IN (...)` 1 = **3 고정**. 페이지 최대 크기(100)를 배치 크기와 맞춰 IN 쿼리가 한 번에 끝난다
- 첫 페이지 결과가 size보다 적으면 Spring Data가 count를 생략해 2, 빈 목록이면 1
- 컬렉션 fetch join + 페이징: Hibernate 7.4 + MySQL에서는 메모리 페이징이 아니라 LIMIT을 서브쿼리(derived table)로 내려 쿼리 1개로 DB 페이징이 됐다 (`DatasetListFetchStrategyTest`에서 SQL 확인). 그래도 inner join이라 컬럼 없는 데이터셋이 빠지고, 컬렉션 필드로 먼저 정렬하면 메모리 페이징으로 바뀌어서 배치 로딩을 택했다. 메모리 페이징은 `fail_on_pagination_over_collection_fetch: true`로 예외가 나게 했다

## 비용

(작성 예정)
