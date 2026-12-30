# 대용량 비동기 다운로드 (FR-11·NFR-04, 완료)

- 기준일: 2026-12-29 (main `e7d6b78`. PR A~D 모두 머지)
- 이슈: [#12](https://github.com/yuseon7667/dataGate/issues/12) [FR-11] 대용량 비동기 다운로드 (닫힘)
- 일정 (Notion ①): 12/26 요청 API·worker, 12/27 스트리밍 CSV/ZIP·50만 행 측정. 밀려서 12/29에 모두 끝냈다
- 완료 기준 (Notion ③)
  - FR-11: **202 + jobId, 상태 조회, 같은 요청 중복 실행 없음**
  - NFR-04: 50만 행 생성 중 힙 사용량 기록, 전체 적재 방식과 비교

## 목표

API 키 이용자가 데이터셋 전체를 CSV·ZIP 파일로 받는다. 오래 걸리므로 요청은 바로 202로 받고, worker가 뒤에서 파일을 만든다.

| API (`X-API-Key` 인증) | 응답 | PR |
| --- | --- | --- |
| `POST /open-api/v1/datasets/{datasetId}/exports` (`Idempotency-Key` 헤더, 본문 `{"format":"CSV"}`) | 202 + jobId | A |
| `GET /open-api/v1/exports/{jobId}` | 상태 | A |
| `GET /open-api/v1/exports/{jobId}/file` | 파일. 미완료 409, 보관 기간 지남 410 | B-2 |

### 다른 기능에서 넘겨받은 조건
- `dataset.md`: 여러 트랜잭션으로 나눠 읽으면 재업로드 때 두 버전이 섞인다 → 결정 4
- `open-api.md`: Open API 요청에는 TenantContext가 없다. 범위는 키의 데이터셋(`OpenApiPrincipal.datasetId`), 호출마다 PUBLISHED 확인
- `tenant-isolation.md`: export worker는 `TenantContext`를 쓰지 않는 것으로 확정하고 그 문서를 고쳤다 (PR B-2)
- Notion ERD 3-9 ExportJob

## PR

- [x] PR A: `export_job` 테이블(V8), 요청·상태 조회 API, 중복 요청 방지 (#48)
- [x] PR B-1: worker, CSV/ZIP 생성, 재시도 (#49)
- [x] PR B-2: 파일 다운로드, 만료 파일 삭제 (#50)
- [x] PR C: 50만 행 메모리·시간 측정(NFR-04), README 수치 (#51)
- [x] PR D: 키별 작업 수 제한 (#52)

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/29 | 1. 같은 `Idempotency-Key`로 다시 요청하면 기존 jobId를 202로 준다. 형식(CSV/ZIP)이 다르면 409 | 동시에 와도 키 행 잠금(결정 19)으로 하나만 만든다. `UNIQUE(api_key_id, idempotency_key)`는 안전장치 |
| 12/29 | 2. worker의 작업 잡기 / 파일 생성 / 완료 기록은 **트랜잭션을 나눈다** | 파일을 만드는 내내 작업 행을 잠그지 않는다 |
| 12/29 | 3. PROCESSING이 10분을 넘으면 다시 잡는다. 최대 3회 시도 | 서버가 중간에 죽으면 작업이 영원히 멈춘다. 10분은 PR C 측정 뒤 유지하기로 했다 (결정 17) |
| 12/29 | 4. 행은 **읽기 트랜잭션 하나** 안에서 row_no 순으로 5,000행씩 읽는다 | 메모리가 행 수에 비례하지 않고, 도중에 재업로드돼도 버전이 섞이지 않는다 |
| 12/29 | 5. 파일은 서버 디스크에 두고 24시간 뒤 지운다 | EC2 한 대라 충분하다. 서버가 늘면 공유 저장소(S3 등)가 필요하다 |
| 12/29 | 6. ERD대로 테넌트 컬럼 없이, 이용자 조회에는 항상 `api_key_id` 조건을 건다 | Open API에는 TenantContext가 없어 필터를 달아도 꺼져 있다 |
| 12/29 | 7. 스케줄러 스레드를 1개에서 4개로 늘린다 (PR B, `application.yml`) | 1개면 긴 다운로드가 키 만료·사용량 집계를 막는다 |
| 12/29 | 8. 잡을 때의 `attempt_count`가 그대로일 때만 완료·실패를 기록한다. 파일 이름은 `{jobId}-{시도}.csv` | 제한 시간을 넘겨 다시 잡힌 작업을 늦게 끝난 worker가 덮어쓰지 못한다 |
| 12/29 | 9. 생성 전에 데이터셋이 폐기되면 재시도 없이 FAILED | 다시 해도 결과가 같다 |
| 12/29 | 10. CSV 헤더는 `std_name`, UTF-8 BOM 없음 | Open API도 원본 헤더를 공개하지 않는다. BOM은 프로그램에서 첫 컬럼명에 섞일 수 있다 (엑셀에서 바로 열면 한글이 깨질 수 있다) |
| 12/29 | 11. `=`·`+` 등으로 시작하는 값도 원본 그대로 쓴다 | 값을 바꾸면 데이터가 달라진다. 엑셀 수식 실행 위험은 API 문서(`@Operation`)에 적었다 |
| 12/29 | 12. 작업을 잡는 트랜잭션은 READ COMMITTED | REPEATABLE READ에서는 대기 작업이 없는 조회도 새 요청 INSERT를 막는다 (학습 테스트로 확인) |
| 12/29 | 13. FAILED 작업의 파일 요청은 409 `EXPORT_FAILED`, 만드는 중이면 409 `EXPORT_NOT_READY` | 이용자 프로그램이 더 기다릴지 멈출지 구분한다 |
| 12/29 | 14. 보관 기한 전인데 디스크에 파일이 없으면 만료와 같은 410 + 서버 error 로그 | 이용자가 할 일(새 `Idempotency-Key`로 다시 요청)이 같다 |
| 12/29 | 15. 만료 파일은 디스크에서 먼저 지우고 `file_path`를 비운다. 작업 행과 COMPLETED 상태는 남긴다 | 반대 순서면 중간에 실패했을 때 어느 작업의 것인지 모르는 파일이 남는다 |
| 12/29 | 16. `batch-size` 5,000 유지 | 20,000이 0.3초쯤 빠르지만 한 번에 들고 있는 행이 4배다 |
| 12/29 | 17. 제한 시간 10분 유지 | 로컬에서 50만 행이 2~3초라 여유가 크다. EC2에서 다시 확인한다 |
| 12/29 | 18. 키 하나가 동시에 가질 수 있는 작업은 요금제와 상관없이 5개. 넘으면 429 `EXPORT_LIMIT_EXCEEDED` | 디스크 보호가 목적이다. 50만 행 CSV 기준 키당 약 224MB. 요청 횟수가 아니라 대기·처리 중 + 보관 기간이 남은 완료 작업을 센다 |
| 12/29 | 19. 요청할 때 `api_key` 행을 `FOR UPDATE`로 잠그고 READ COMMITTED로 센다 | 새 행을 추가하는 경쟁이라 `@Version`으로 막을 수 없다. REPEATABLE READ면 잠금을 얻은 뒤에도 앞 요청의 작업이 안 보인다 |

ERD에 없는 컬럼 1개를 추가한다: `dataset_version` (파일을 만든 시점의 데이터셋 버전. 요청 뒤 재업로드될 수 있다)

### 아직 안 정한 것
- 서버 전체 디스크 보호: 키별 제한만으로는 키 100개면 최대 약 22GB까지 쌓일 수 있다. 4주차에 EC2 디스크 크기와 함께 정한다
- 이용자가 파일을 직접 지우는 API: 없으면 5개를 다 쓴 뒤 길게는 24시간을 기다려야 한다

### 범위 밖
- 작업 취소, 진행률, 필터를 적용한 다운로드

## 완료된 것

### PR A: 요청·상태 조회 API (#48, 12/29 머지)
- `V8__create_export_job.sql`: ERD + `dataset_version`. `idempotency_key`만 `utf8mb4_bin` (테이블 기본 `_ci`면 `abc`와 `ABC`가 같은 요청이 된다)
- `export/domain`: `ExportJob`(`start`·`complete`·`fail`로만 상태 변경), `IdempotencyKey`(1~100자, 공백 없는 ASCII), `ExportFormat`, `ExportJobStatus`
- `export/application/ExportJobService`
  - `request`: 데이터셋 접근 404(`OpenApiDatasetService.get` 재사용) → 멱등키 400 → 형식 다름 409 `IDEMPOTENCY_KEY_REUSED`
  - 동시 요청 처리는 PR D에서 `api_key` 행 잠금 방식으로 바꿨다 (결정 19). UNIQUE 제약은 마지막 안전장치로 남는다
  - `get`: `id + api_key_id`로 조회. 다른 키의 작업은 없는 작업과 같은 404
- `export/api/ExportController`: 202 + `Location`. 응답에 `file_path`·`error_message`를 넣지 않는다
- 다른 기능 코드 수정 없음 (`openapi`의 `OpenApiPrincipal`·`OpenApiDatasetService`를 읽기만)
- 테스트 +27: `IdempotencyKeyTest` 10, `ExportJobTest` 6, `ExportRequestIntegrationTest` 11 (동시 요청 8개 → 작업 1개 포함)
- 결함 주입 5건 모두 잡음: 경쟁 복구 제거, `api_key_id` 조건 제거, 데이터셋 접근 확인 제거, 형식 비교 제거, 멱등키 collation을 `_ci`로
- 전체 테스트 580개 통과, JaCoCo 라인 96.6% (1468/1520). 두 묶음으로 나눠 돌리고 커버리지를 합산한 값

### PR B-1: worker와 파일 생성 (#49, 12/29 머지)
- `ExportScheduler`(5초마다) → `ExportJobQueue.recoverStale` → `ExportWorker.processNext` 반복. 시도가 실패하면 그 차례는 멈추고 다음 5초에 다시 한다
- `ExportJobQueue`: 잡기(`SKIP LOCKED`)·완료·실패 기록. 메서드마다 짧은 트랜잭션
- `ExportFileWriter`: REPEATABLE READ 읽기 트랜잭션 하나로 5,000행씩 읽어 쓴다. 쓴 행 수가 `row_count`와 다르면 실패
- `ExportJob`: `failAttempt`(3회 미만이면 PENDING, 다 쓰면 FAILED), `isProcessingAttempt`
- 설정: `datagate.export.*`, 스케줄러 스레드 4개. **prod는 환경변수 `EXPORT_DIR` 필수** (없으면 앱이 뜨지 않는다)
- `openapi`의 `DataRowQuery`·`OpenApiDatasetQuery`를 수정 없이 재사용. 둘 다 JdbcTemplate이라 `TenantContext.runAs`는 쓰지 않는다
- 학습 테스트 9개: `SkipLockedLearningTest` 6, `ExportSnapshotLearningTest` 3 (읽기 트랜잭션 하나면 도중 재업로드가 커밋돼도 처음 버전만 보인다)
- 테스트 +33 (학습 테스트 포함). 결함 주입 6건 모두 잡음: SKIP LOCKED 제거, 시도 번호 비교 제거, 격리 수준 낮춤, 실패 파일 삭제 제거, 제한 시간 경계, 행 수 비교 제거
- 전체 테스트 613개 통과, JaCoCo 라인 96.7% (1591/1645). 세 묶음으로 나눠 돌리고 합산한 값

### PR B-2: 파일 다운로드와 만료 삭제 (#50, 12/29 머지)
- `GET /open-api/v1/exports/{jobId}/file`: 작업 404 → PUBLISHED 404 → 상태 409 → 만료 410 순서로 확인. 파일 이름 `dataset-{id}-v{버전}.csv|zip`
  - Spring의 Resource 응답이라 메모리에 올리지 않고 보내고 `Range`(이어받기)를 지원한다. Range 요청도 1회 호출로 센다
  - 전송 중에는 트랜잭션(DB 연결)을 잡지 않는다
  - `ExportController`에 `BusinessException` 처리기를 따로 둔다. 없으면 `Accept: text/csv`로 부른 요청의 오류가 JSON으로 나가지 않는다 (결함 주입으로 확인)
- `ExportCleanupService`(매시 20분): 만료 파일 삭제, 주인 없는 파일(24시간 지남 + `{jobId}-{시도}` 이름 + 기록 없음 + 만드는 중 아님) 삭제
- 엑셀 수식 위험 안내는 `@Operation` 설명에 적었다
- 테스트 +15. 결함 주입 7건 모두 잡음: JSON 오류 처리기 제거, PUBLISHED 확인 제거, 만료 경계, `api_key_id` 조건 제거, 파일 이름 검사 완화, 사용 중 확인 제거, 파일 존재 확인 제거
- 전체 테스트 628개 통과, JaCoCo 라인 96.8% (1672/1728). 네 묶음으로 나눠 돌리고 합산한 값

### PR C: 50만 행 측정 (#51, 12/29 머지)
- `ExportPerfTest`(`@Tag("perf")`): `memory`, `time`, `smallHeap`. 최대 힙은 `-PperfHeap`으로 정한다 (`build.gradle`에 추가)
- 늘어난 힙: 5,000행씩 2.1MB, 전체 적재 210.2MB. 최대 힙 256MB에서 5,000행씩은 완료, 전체 적재는 `OutOfMemoryError`
- 시간: CSV 1.9초(44.7MB), ZIP 2.5초(8.3MB). 자세한 표는 README
- 운영 코드 변경 없음

### PR D: 키별 작업 수 제한 (#52, 12/29 머지)
- `ExportJobService.request`: 데이터셋 404 → 멱등키 400 → **키 행 잠금** → 기존 작업(202 또는 409) → 한도 429 → 저장. 짧은 트랜잭션 하나
- 같은 멱등키 재요청은 한도가 차 있어도 기존 작업을 돌려준다. 다른 키의 요청은 서로 기다리지 않는다
- 설정: `datagate.export.max-jobs-per-key: 5`
- `apikey` 코드는 고치지 않고 행만 잠근다 (네이티브 쿼리, 인증된 자기 키의 id만)
- 테스트 +7 (`ExportLimitIntegrationTest`). 결함 주입 5건 모두 잡음: 잠금 제거, REPEATABLE READ로 변경, 만료 경계, 한도 확인을 기존 작업 확인보다 먼저, 한도 1개 초과 허용
- 전체 테스트 635개 통과, JaCoCo 라인 96.8% (1674/1730). 네 묶음으로 나눠 돌리고 합산한 값

## 남은 것 (4주차 배포 때)

- [ ] 운영 환경변수 `EXPORT_DIR` 등록. 재시작해도 비워지지 않는 폴더로 정한다
- [ ] 서버 전체 디스크 보호 방법 정하기 (위 "아직 안 정한 것")
- [x] EC2에서 시간 재측정 (12/30, `scripts/ec2-perf.sh`): 50만 행 CSV 4.2~5.8초, ZIP 4.8~5.4초. 제한 시간 10분 유지

## 주의사항

- 이용자 요청에서 `ExportJobRepository.findById`를 쓰지 않는다. 테넌트 필터가 없어 다른 키의 작업이 보인다
- 파일을 만드는 동안 DB 연결 1개를 계속 쓴다
- 테스트 프로필은 worker를 끄고(`worker-cron: "-"`) 2행씩 읽는다. 테스트가 `ExportWorker.processNext()`를 직접 부른다
- 같은 멱등키의 작업이 FAILED여도 같은 작업을 돌려준다. 다시 만들려면 새 `Idempotency-Key`가 필요하다
- 테스트에서 `api_key`·`dataset`을 지우기 전에 `export_job`을 먼저 지운다 (FK)
