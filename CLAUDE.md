# DataGate

멀티테넌트 데이터 Open API SaaS 백엔드. 고객사(테넌트)가 데이터셋을 올리면 Open API로 공개하고, API 키·사용량 제한·대용량 다운로드를 관리한다.
이직 포트폴리오용 1인 프로젝트이며, 2개월 차에는 이 코드에 결함을 주입해 테스트를 검증하는 에이전트(DataGate Breaker)를 만든다.

- 기획서와 요구사항(FR/NFR/AG/DOC ID): Notion "이직용 SaaS 백엔드 프로젝트 기획서"
- 일정: 1개월 차 2026-12-07 ~ 2027-01-03 (DataGate), 2개월 차 2027-01-04 ~ 01-31 (에이전트)

## 나에 대해

- Java/Spring 실무 개발자 (SI, eGov·Open API·대용량 다운로드 경험). JPA 심화, 멀티테넌트, 테스트 자동화는 이 프로젝트에서 익히는 중이다.
- 낯선 기술이나 패턴을 쓸 때는 왜 쓰는지 두세 줄로 쉽게 설명해 줘.
- 설계와 판단은 내가 한다. 너는 초안, 리뷰, 반복 작업을 맡는다.

## 기술 스택

- Java 21, Spring Boot 4.2, Gradle
- Spring Security + JWT, Spring Data JPA (Hibernate), QueryDSL, JdbcTemplate batchUpdate (대량 적재)
- MySQL 8.4, Flyway, Redis 7 (rate limit)
- JUnit 5, MockMvc, Testcontainers (MySQL), JaCoCo, p6spy
- springdoc-openapi, Docker / docker-compose, GitHub Actions, EC2 (t3.small)

새 라이브러리 추가, 버전 변경은 먼저 물어보고 진행한다.

## 명령어

```bash
./gradlew build          # 빌드 + 테스트
./gradlew test           # 테스트만
./gradlew test --tests "패키지.클래스명"   # 특정 테스트
./gradlew jacocoTestReport               # 커버리지 리포트
docker compose up -d     # 로컬 MySQL·Redis
```

## 패키지 구조 (제안, 레포 생성 후 확정)

```
com.datagate
├─ tenant / member       # 테넌트, 회원, 역할(OWNER/ADMIN/VIEWER)
├─ dataset               # Dataset, DatasetColumn, DataRow, CSV 적재
├─ apiapplication / apikey  # 활용 신청, API 키 발급·만료·폐기 (application은 계층 이름과 겹쳐 apiapplication)
├─ openapi               # 외부 조회 API, API 키 인증 필터, rate limit
├─ usage                 # 키별 일일 사용량 집계 배치·조회 (FR-10)
├─ export                # ExportJob, 비동기 다운로드 worker
└─ common                # 보안, 예외 처리, 테넌트 필터, 공통 설정
```

각 도메인 패키지는 `domain / application(service) / api(controller) / infra(repository)` 로 나눈다.

**예외: `com.datagate.study`** — JPA 학습용 실습 패키지(main에 머지하지 않음). 위 하위 패키지 구조, 표준용어 접미사, 테스트 assert 규칙을 적용하지 않는다.

## 코드 규칙

- **표준용어**: 고객 데이터셋의 표준 컬럼명(DatasetColumn `std_name`)에 접미사 `_cd`(코드), `_nm`(이름), `_dt`(일시)를 적용한다. DataGate 자체 테이블은 Notion ERD의 컬럼명(`name`, `status`, `created_at` 등)을 따른다.
- **상태 전이**: Dataset(DRAFT → PUBLISHED → DEPRECATED), ApiApplication(REQUESTED → APPROVED/REJECTED)은 도메인 메서드로만 바꾼다. setter로 상태를 바꾸지 않는다. 허용 안 된 전이는 예외.
- **테넌트 격리**: 테넌트 소유 엔티티는 항상 Hibernate Filter를 거친다. 필터를 우회하는 쿼리를 새로 만들 때는 이유를 주석과 PR에 적는다.
  필터가 안 걸리는 경로: `findById`/`getReferenceById`, 네이티브 쿼리, JdbcTemplate, 트랜잭션 밖 쿼리 메서드. 새 테넌트 엔티티에는 `@Filter(TenantFilters)`를 달고 리포지토리 타입에 `@Transactional(readOnly = true)`를 단다.
- **동시성**: 승인처럼 경쟁이 생기는 엔티티는 `@Version` 낙관적 락. 작업 큐는 `SELECT ... FOR UPDATE SKIP LOCKED`.
- **API 키**: SHA-256 해시만 저장. 원문은 발급 응답에서 1회만 노출하고 로그에도 남기지 않는다.
- **트랜잭션**: 서비스 계층에 둔다. 조회는 `readOnly = true`.
  예외: 테넌트 소유 엔티티의 리포지토리 타입에는 `@Transactional(readOnly = true)`를 단다. 쓰기 경계가 아니라 쿼리 메서드가 테넌트 필터를 거치게 하기 위한 것이다 (FR-03).
- **N+1**: 목록 조회는 fetch join 또는 batch size로 처리하고, 쿼리 수를 테스트로 확인한다.
- Flyway 마이그레이션은 이미 적용된 파일을 수정하지 않고 새 버전 파일을 추가한다.

## 테스트 규칙

- 테스트 없는 기능 추가·수정은 하지 않는다. 코드를 바꾸면 관련 테스트도 같이 쓴다.
- 도메인 로직은 단위 테스트, 테넌트 격리·락·rate limit은 Testcontainers 통합 테스트.
- 경계값(rate limit 한도, 만료 시각)과 실패 케이스를 꼭 포함한다.
- 작업을 끝냈다고 말하기 전에 `./gradlew test`가 통과하는지 확인하고 결과를 알려 준다.
- 커버리지 목표: JaCoCo 라인 60% 이상.

## 일하는 방식

1. 기능 작업은 먼저 계획(바꿀 파일, 접근 방법)을 보여주고, 내가 확인한 뒤 수정한다.
2. 한 번에 요구사항 하나(FR-xx 단위)씩 작게 진행한다.
3. "분석만 해 줘"라고 하면 파일을 수정하지 않는다.
4. 확실하지 않은 것(Spring Boot 4.2 호환성, 라이브러리 API)은 추측하지 말고 확실하지 않다고 말한다.
5. 커밋 메시지와 PR 제목에 요구사항 ID를 붙인다. 예: `FR-07 API 키 만료 처리`

## 세션 규칙 (기능별 분리)

- 한 세션은 하나의 기능만 다룬다. 기능별 진행 상황은 `docs/handoff/<기능>.md`에 있다.
  - 현재 기능: `project-setup`, `auth`, `member-roles`, `dataset`, `tenant-isolation`, `api-application`, `open-api`, `rate-limit`, `usage`, `export`
- 세션을 시작하면 해당 handoff 문서를 먼저 읽고, 남은 작업부터 이어간다.
- 다른 기능의 코드 수정이 필요해 보이면 직접 고치지 말고 먼저 알려 준다.
- 세션을 마칠 때(또는 내가 요청할 때) 해당 handoff 문서를 최신 상태로 갱신한다.
- 여러 기능에 공통인 구조·컨벤션이 바뀌면 이 파일도 갱신한다. 갱신 전에 바꿀 내용을 먼저 보여준다.
- 새 기능을 시작하면 `docs/handoff/`에 새 문서를 만들고 위 목록에 추가한다.

## 금지 사항

- 비밀값(DB 비밀번호, JWT 키, API 키)을 코드나 Git에 넣지 않는다. `.env`와 GitHub Secrets만 쓴다.
- 1개월 차 범위 밖 기능(SQS, ECS/Terraform, 앱 내 LLM 기능·RAG, 프론트엔드)은 만들지 않는다.
- 내가 요청하지 않은 대규모 리팩터링이나 포맷 변경을 하지 않는다.

## 문서

- README: 구성도, 실행법, 측정 수치, 비용
- `docs/handoff/<기능>.md`: 기능별 진행 상황과 결정사항 (세션 시작 시 읽고, 마칠 때 갱신)
- `docs/ai-log.md`: 주 1회 "맡긴 일 / 틀린 답 / 어떻게 알아챘는지" 3줄 기록
