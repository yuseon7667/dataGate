# DataGate

멀티테넌트 데이터 Open API SaaS 백엔드. 고객사(테넌트)가 데이터셋을 올리면 Open API로 공개하고, API 키·사용량 제한·대용량 다운로드를 관리한다.

## 구성도

```mermaid
flowchart LR
    provider["제공 테넌트<br/>데이터셋 등록·승인"]
    consumer["이용 테넌트<br/>활용 신청·키 발급"]
    client["외부 프로그램<br/>데이터 조회<br/>파일 다운로드"]

    subgraph ec2["EC2 t3.small (Docker Compose)"]
        subgraph app["Spring Boot 앱"]
            admin["관리 API<br/>JWT 인증<br/>테넌트 필터"]
            open["Open API<br/>API 키 인증<br/>사용량 제한"]
            jobs["예약 작업<br/>다운로드 파일 생성<br/>키 만료<br/>사용량 집계"]
        end
        mysql[("MySQL 8.4<br/>데이터 · 작업 큐")]
        redis[("Redis 7<br/>키별 하루 호출 수")]
        files[("디스크 볼륨<br/>다운로드 파일")]
    end

    provider --> admin
    consumer --> admin
    client -->|X-API-Key| open
    admin --> mysql
    open --> mysql
    open --> redis
    open -->|파일 받기| files
    jobs --> mysql
    jobs --> redis
    jobs --> files
```

- **관리 API와 Open API는 인증을 나눴다.** 관리 API(`/api/**`)는 JWT로 로그인한 회원이 쓰고, 테넌트 필터가 다른 테넌트의 데이터를 막는다. Open API(`/open-api/**`)는 API 키로만 쓰고, 키에 묶인 데이터셋 하나만 조회한다
- **사용량 제한은 Redis로 센다.** Redis가 멈추면 제한 없이 응답한다. 제한보다 조회가 되는 것을 우선했다
- **다운로드는 비동기다.** 요청하면 작업만 MySQL에 넣고 202로 답한다. 예약 작업이 `SELECT ... FOR UPDATE SKIP LOCKED`로 꺼내 파일을 만든다

배포 흐름:

```mermaid
flowchart LR
    merge["main 머지"] --> ci["CI<br/>빌드 · 테스트"] --> image["이미지 빌드"] --> ghcr[("GHCR")]
    image --> ssm["AWS SSM<br/>배포 명령"] --> server["EC2<br/>앱 교체 · 헬스체크"]
    ghcr -.->|이미지 받기| server
    server -->|정상이 되지 않으면| rollback["이전 버전으로<br/>되돌림"]
```

## 기술 스택

Java 21, Spring Boot 4.2, Gradle, Spring Security, Spring Data JPA, QueryDSL, MySQL 8.4, Flyway, Redis 7, Testcontainers, JaCoCo, springdoc-openapi, GitHub Actions

## 실행법

필요한 것: JDK 21, Docker

```bash
cp .env.example .env          # 값 채우기 (Windows: copy .env.example .env)
docker compose up -d          # 로컬 MySQL·Redis
./gradlew bootRun             # .env 값을 환경변수로 자동 주입 (build.gradle)
```

앱까지 컨테이너로 띄우기 (배포 전 확인용, JDK 없이 Docker만 있으면 된다):

```bash
docker compose --profile app up -d --build   # 앱(prod 프로필)·MySQL·Redis
docker compose --profile app down            # 전부 내리기. 데이터는 볼륨에 남는다
```

- `bootRun`과 앱 컨테이너는 둘 다 8080을 쓰므로 하나만 띄운다. 로컬 DB는 같이 쓴다.

- IDE에서 메인 클래스를 바로 실행할 때는 `.env`가 자동으로 읽히지 않는다. 실행 설정에 환경변수를 넣거나 Gradle `bootRun`으로 실행한다.
- Windows에 MySQL을 직접 설치해 두었다면 3306 포트가 겹친다. 그 MySQL 서비스를 중지하거나 compose 포트를 바꾼다.

- Health: http://localhost:8080/actuator/health
- Swagger UI: http://localhost:8080/swagger-ui.html

## 배포

EC2(t3.small, 서울) 한 대에 `docker-compose.prod.yml`로 앱·MySQL·Redis를 띄운다. 외부에는 앱(80)만 연다. 서버 만들기부터 확인까지의 순서는 [docs/deploy-ec2.md](docs/deploy-ec2.md)에 있다.

main에 머지하면 GitHub Actions가 CI를 통과한 커밋으로 이미지를 만들어 GHCR에 올리고, AWS SSM으로 서버의 앱을 교체한다. 새 버전이 정상이 되지 않으면 이전 버전으로 되돌린다. 설정과 사용법은 [docs/deploy-cd.md](docs/deploy-cd.md)에 있다.

## 테스트

```bash
./gradlew test                 # Docker 실행 중이어야 함 (Testcontainers)
./gradlew jacocoTestReport     # build/reports/jacoco/test/html
./gradlew perfTest             # 성능 측정(@Tag("perf"))만 실행. 기본 test에서는 빠진다
```

- 테스트 635개, JaCoCo 라인 커버리지 96.8% (1,674/1,730줄, 2026-12-29). 목표는 60% 이상
- 테넌트 격리·락·사용량 제한은 Testcontainers로 실제 MySQL·Redis를 띄워 시험한다. PR마다 CI가 전체 테스트를 실행한다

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
- 켜고 나서 배치가 클수록 빨랐던 것은 로컬 환경의 영향이 크다. 앱은 Windows, MySQL은 Docker Desktop 안에 있어 DB 왕복(200회 → 20회)이 비쌌다. 앱도 컨테이너로 띄우면 같은 PC에서도 배치 크기별 차이가 거의 없다(1.2~1.4초). 아래 EC2도 같다
- 1차 읽기(파일 전체 파싱 + 타입 판단)는 0.2초로, 파일을 두 번 읽는 비용은 적재 시간에 비해 작다

**EC2(t3.small)에서 다시 잰 값**

- 환경: 앱(`-Xmx512m`)·MySQL 8.4·Redis가 한 서버의 컨테이너. `rewriteBatchedStatements=true`. 측정일 2026-12-30
- 방법: 서버에서 `scripts/ec2-perf.sh`. 임시 DB와 앱을 따로 띄우고 업로드 API로 같은 형태의 10만 행(8.1MB)을 올렸다. 배치 크기마다 앱을 새로 띄워 10만 행으로 한 번 예열한 뒤 3번 잰 평균

| 배치 크기 | 1차 읽기 | 적재 | 전체 (최소~최대) | 행/초 |
| --- | --- | --- | --- | --- |
| 500 | 0.6s | 3.3s | 3.9s (3.2~4.4) | 약 25,700 |
| 1,000 | 0.6s | 3.2s | 3.7s (3.3~4.5) | 약 26,700 |
| **5,000 (현재 기본값)** | 0.6s | 3.1s | 3.7s (3.3~4.4) | 약 26,700 |

- 배치 크기별 차이(0.2초)가 같은 크기 안에서의 편차(약 1.2초)보다 작다. 앱과 DB가 같은 서버에 있어 왕복 비용이 작기 때문으로 보인다. 5,000이 느리지 않고, DB를 다른 서버로 옮기면 왕복이 적은 쪽이 유리하므로 그대로 둔다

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

### 50만 행 다운로드 파일 생성 (NFR-04)

- 조건: 8컬럼 50만 행. 운영 코드(`ExportFileWriter`)에서 한 번에 읽는 행 수만 바꿔 비교했다. "전체 적재"는 모든 행을 한 번에 읽는다
- 환경: 로컬 Windows 11 + Docker Desktop, Testcontainers MySQL 8.4, G1 GC. 측정일 2026-12-29
- 방법: `./gradlew perfTest --tests '*ExportPerfTest.memory' -PperfHeap=2g` (`time`은 512m, `smallHeap`은 256m)

**메모리**: 생성 중 늘어난 힙 (시작 전 약 70MB)

| 행 수 | 5,000행씩 (현재) | 전체 적재 |
| --- | --- | --- |
| 10만 | 2.3MB | 41.5MB |
| 30만 | 2.1MB | 126.2MB |
| 50만 | **2.1MB** | **210.2MB** |
| 50만, 최대 힙 256MB | 완료 (2.6초) | `OutOfMemoryError` |

- 전체 적재는 행 수에 비례해 늘고, 나눠 읽으면 행 수와 상관없이 일정하다
- 읽는 도중 GC를 실행하고 살아남은 양을 쟀다. 그냥 사용량을 재면 치우지 않은 쓰레기가 섞인다. 쿼리가 끝난 뒤에 재서 JDBC 드라이버가 결과를 받는 순간의 사용량은 빠져 있다 (전체 적재의 실제 최댓값은 더 크다)

**시간과 파일 크기**: 50만 행. 예열한 뒤 순방향·역방향으로 한 번씩 잰 평균

| 한 번에 읽는 행 | CSV (44.7MB) | ZIP (8.3MB) |
| --- | --- | --- |
| 1,000 | 2.3s | 2.8s |
| **5,000 (현재 기본값)** | 1.9s | 2.5s |
| 20,000 | 1.6s | 2.2s |

- 20,000행이 0.3초쯤 빠르지만 한 번에 들고 있는 행이 4배라 5,000행을 유지한다

**EC2(t3.small)에서 다시 잰 값**: 50만 행, 5,000행씩, 앱 최대 힙 512MB. `scripts/ec2-perf.sh`로 다운로드 API를 호출해 잰 서버의 파일 생성 시간. 측정일 2026-12-30

| 형식 | 1회 | 2회 | 파일 |
| --- | --- | --- | --- |
| CSV | 5.8s | 4.2s | 41.8MB |
| ZIP | 5.4s | 4.8s | 7.8MB |

- 로컬의 2~3배지만 작업 제한 시간(10분)에는 여유가 크다
- 50만 행 업로드는 15.0초(1차 읽기 2.0초, 적재 13.0초)

### Open API 행 조회 부하 (NFR-03)

- 조건: 8컬럼 10만 행 데이터셋, 한 번에 100행. 가상 사용자(VU) 50명이 쉬지 않고 첫 페이지와 커서로 이어지는 다음 페이지를 번갈아 5분 조회 (예열 1분은 제외)
- 환경: 앱(`-Xmx512m`)·MySQL 8.4·Redis가 EC2 t3.small(vCPU 2개) 한 대의 컨테이너. 부하는 외부 PC에서 인터넷으로 줬다. 측정일 2026-12-30
- 방법: 서버에서 `scripts/ec2-k6-env.sh`로 임시 DB와 앱을 띄우고, PC에서 `scripts/k6/open-api.js`(k6 2.4.0)를 실행. API 키 인증과 사용량 제한(Redis)을 모두 거치며 한도 숫자만 크게 늘렸다

| 구분 | TPS | p50 | p95 | p99 | 실패 |
| --- | --- | --- | --- | --- | --- |
| **행 조회 전체 (VU 50, 5분)** | **251.7** | 189ms | **376ms** | 462ms | 0 / 75,524 |
| - 첫 페이지 | | 189ms | 375ms | 464ms | |
| - 다음 페이지 (커서) | | 189ms | 377ms | 460ms | |
| 드문 값 필터 (VU 5, 1분) | 12.3 | 387ms | 591ms | 640ms | 0 / 739 |

- **목표: 같은 조건(VU 50, 5분)에서 p95 500ms 이하, 실패 0건.** 첫 측정 뒤에 정했고 지금은 만족한다. `open-api.js`가 이 기준을 넘으면 실패로 끝난다. 필터 조회에는 시간 목표를 두지 않았다
- 응답 시간에는 인터넷 왕복이 들어 있다. DB를 쓰지 않는 헬스체크가 p50 10ms였다
- CPU가 한계로 보인다. 10초마다 잰 상위 10% 지점이 앱 143%, MySQL 63%로, 더하면 vCPU 2개(200%)에 가깝다. Redis는 3%였다
- 첫 페이지와 다음 페이지의 시간이 같다. 다만 앞쪽 두 페이지만 쟀으므로 깊은 페이지에서도 같은지는 재지 않았다
- 드문 값 필터는 마지막 행 하나만 맞는 조건이다. 인덱스가 없어 10만 행의 JSON을 모두 비교하므로, 사용자가 5명인데도 훨씬 느리다

## 비용

EC2 서버, 디스크, 공인 IP에서 요금이 나온다. 쓰지 않을 때는 서버를 중지한다. 어림잡은 금액과 끄는 방법은 [docs/deploy-ec2.md](docs/deploy-ec2.md#끄기와-비용)에 있다.
