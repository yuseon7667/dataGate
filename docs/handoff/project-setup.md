# 프로젝트 기반 (패키지·프로필·Flyway·테스트·CI)

- 기준일: 2026-12-30 (Docker·EC2 배포 반영. 그 외 내용은 12/17 `f852718` 기준)
- 관련 PR: 초기 세팅 `b1b69ce`, [#13](https://github.com/yuseon7667/dataGate/pull/13) chore: 도메인 패키지 구조와 프로필 분리
- 일정: 준비 주간(11/30~12/6), 1주차 12/7

## 목표

모든 기능이 공통으로 쓰는 기반을 만든다: 도메인 패키지 구조, 프로필별 설정(local/prod/test), Flyway로만 관리하는 스키마, Testcontainers 통합 테스트, PR마다 도는 CI. 비밀값 없이도 누구나 클론해서 테스트를 돌릴 수 있어야 한다.

## 완료된 것

- Spring Boot 4.2 / Java 21 / Gradle 프로젝트 초기 세팅
  - 의존성: webmvc, security, oauth2-resource-server, validation, actuator, data-jpa, flyway(+mysql), QueryDSL 7.8(OpenFeign 포크), data-redis, springdoc 3.2.1, p6spy starter 2.1.0, Testcontainers(MySQL), JaCoCo
  - 12/17 추가: Apache Commons CSV 1.14.1 (FR-04 CSV 업로드). Boot 4.2 의존성 관리에 없어 `ext.commonsCsvVersion`으로 버전 직접 지정
- 도메인 패키지 구조: `tenant / member / auth / dataset / apiapplication / apikey / openapi / export / common`
  - 활용 신청 도메인은 `apiapplication` (12/21 변경, `application`은 계층 이름과 겹침. `api-application.md` 결정 H)
  - 각 도메인은 `domain / application / api / infra`로 나눈다
- 프로필 분리
  - `application.yml`: 공통. `spring.profiles.default: local`, `open-in-view: false`, `ddl-auto: validate`, `default_batch_fetch_size: 100`
    - 12/17 추가 (FR-04)
      - `spring.datasource.hikari.data-source-properties.rewriteBatchedStatements: true`: MySQL 드라이버가 batchUpdate를 여러 행짜리 INSERT 한 문장으로 묶는다. URL이 아니라 여기 둬서 local·prod·Testcontainers 모두 적용
      - `spring.servlet.multipart.max-file-size` / `max-request-size: 50MB` (기본 1MB)
      - `datagate.upload.batch-size: 5000` (data_row 배치 크기. 처음 1,000에서 측정 후 5,000으로 바꿈)
    - 12/17 추가 (NFR-02, 승인받음)
      - `spring.jpa.properties.hibernate.query.fail_on_pagination_over_collection_fetch: true`: 컬렉션 fetch join + 페이징이 메모리 페이징으로 바뀌면 경고 대신 예외
  - `application-local.yml`: docker compose의 MySQL·Redis, 접속 정보와 `JWT_SECRET`은 환경변수(.env), p6spy 로그 켬
  - `application-prod.yml`: 모든 접속 정보를 환경변수로만 받음. 실제 값 없음
  - `src/test/resources/application-test.yml`: DB·Redis는 Testcontainers가 주입, 테스트 전용 고정 JWT 키
- `./gradlew bootRun` 때 `build.gradle`이 `.env` 값을 환경변수로 넣는다 (이미 있는 OS 환경변수가 우선). `.env.example`에는 변수 이름만 둔다 (`.env`는 Git 제외)
- Flyway: `db/migration` (현재 V1~V4)
- 공통 엔티티: `BaseTimeEntity`(created_at·updated_at), `JpaAuditingConfig`
- 공통 에러 응답: `{code, message}` 형식 (`common/error/`)
  - 400 `INVALID_INPUT`, 401 `AUTHENTICATION_FAILED`, 403 `FORBIDDEN`, 409 `DUPLICATE`
  - 12/17 `GlobalExceptionHandler`에 추가 (FR-04)
    - 409 `CONFLICT`: `OptimisticLockingFailureException` (@Version 충돌)
    - 413 `FILE_TOO_LARGE`: `MaxUploadSizeExceededException`
    - 400 `INVALID_INPUT`: `MultipartException`, `MissingServletRequestPartException` (multipart가 아니거나 file 파트 누락)
  - 기능별 코드는 `BusinessException(status, code, message)`로 만든다 (예: dataset의 404 `NOT_FOUND`, 400 `INVALID_CSV`). 핸들러를 늘리지 않아도 된다
- 테넌트 격리 기반 (12/17, FR-03, 자세한 내용은 `tenant-isolation.md`)
  - 새 패키지 `common/tenant`: `TenantContext`, `TenantContextFilter`, `@FilterDef`(package-info), `TenantFilters`
  - **Boot 기본 `transactionManager`를 `TenantFilterJpaTransactionManager`로 대체** (`TenantFilterConfig`). 트랜잭션 시작·참여 때 테넌트 필터를 켜고 끈다. 자동 설정과 같게 `TransactionManagerCustomizers`를 적용
  - `SecurityConfig`: `BearerTokenAuthenticationFilter` 뒤에 `TenantContextFilter` 추가
- 테스트 기반: `TestcontainersConfiguration`(MySQL 8.4, Redis 7, `@ServiceConnection`)
  - 통합 테스트는 `@SpringBootTest` + `@Transactional` 롤백
  - 예외 (12/17): 실제 커밋·롤백을 봐야 하는 테스트(`DatasetUploadServiceTest`)와 실제 서버 테스트(`DatasetUploadSizeLimitTest`, RANDOM_PORT)는 @Transactional 없이 `@AfterEach`에서 직접 지운다
  - 예외 (12/17, FR-03): 테넌트 필터를 검증하는 테스트(`TenantFilterTest`, `TenantIsolationIntegrationTest`)도 @Transactional 없이 쓴다. 테스트 트랜잭션이 먼저 시작되면 실제 요청과 다른 경로를 탄다
- 성능 측정 테스트 (12/17): `@Tag("perf")`는 기본 `test`에서 빠진다. `./gradlew perfTest`로만 실행하고 결과는 표준 출력으로 본다. CI에서도 돌지 않는다
- CI: `.github/workflows/ci.yml`. PR과 main push마다 `./gradlew build`, JaCoCo HTML 리포트를 artifact로 올림
- 현재 테스트 (12/17, main `9d56019`): 270개 전부 통과, JaCoCo 라인 커버리지 637/658 (약 96.8%)

- Docker (12/29, NFR-05, [#54](https://github.com/yuseon7667/dataGate/pull/54) 머지)
  - `Dockerfile`: 멀티스테이지. `21-jdk`에서 `bootJar` 후 레이어로 나누고, `21-jre-alpine`에서 일반 사용자 `datagate`로 실행. 테스트는 이미지 빌드에서 빼고 CI가 맡는다
  - `.dockerignore`: `.env`가 이미지에 들어가지 않게 제외
  - `docker-compose.yml`: `app` 서비스(`--profile app`일 때만), Redis AOF와 볼륨(`redis-data`), 다운로드 파일 볼륨(`export-data`)
  - 로컬 확인: 가입 → 업로드 → 공개 → 신청·승인 → 키 발급 → 조회 → 다운로드 성공. `down` 뒤 재기동해도 사용량 카운트와 다운로드 파일이 남음. Redis를 멈추면 `/actuator/health` 503, `readiness` 200, rows 조회 200
  - 전체 테스트 635개 통과, JaCoCo 라인 96.8% (1674/1730)

- EC2 수동 배포 (12/29~12/30, NFR-09, [#55](https://github.com/yuseon7667/dataGate/pull/55) 머지)
  - `docker-compose.prod.yml`: 앱만 `80:8080`으로 공개, MySQL·Redis는 포트 없음, `restart: unless-stopped`, 로그 컨테이너당 최대 30MB. 이미지는 `APP_IMAGE`(기본 `datagate-app:local`)
  - `docs/deploy-ec2.md`: 서버 생성부터 확인, 문제 해결, 비용까지의 안내
  - 로컬 확인(별도 볼륨): 빈 DB에 V1~V8 적용, 80 포트로만 접속, 앱이 죽으면 자동 재시작, 메모리 합계 약 1GB
  - EC2 배포 (12/29): t3.small, Ubuntu 26.04, 탄력적 IP. 컨테이너 3개 healthy, 외부에서 80만 열리고 3306·6379·8080은 막힘
  - 인스턴스를 켠 뒤 명령 없이 앱이 다시 떠 있음 (12/30)
  - `scripts/smoke-test.ps1` (12/30): 가입부터 다운로드까지의 흐름과 401·403·404 차단을 외부에서 시험. EC2에서 25개 모두 성공. 실행할 때마다 가짜 테넌트 2개(`smoke-*`)가 DB에 남는다

## 남은 것

- [ ] 12/16 일정의 "통합 테스트 기본 클래스": Testcontainers 세팅은 이미 끝났다. 테스트마다 반복되는 `@SpringBootTest @ActiveProfiles("test") @Import(...) @Transactional`을 묶을지 그때 정한다
- [x] README 갱신 (12/30, DOC-01): 구성도, 배포 흐름, 커버리지, 성능 목표. 비용은 실제 청구액 없이 배포 안내로 연결
- [ ] `docs/ai-log.md`: W48 칸이 비어 있다. 이번 주(W50) 기록도 필요
  - 소재 예: gradlew 실행 권한 누락으로 CI 실패, 테스트에서 1차 캐시 때문에 예전 상태가 보일 뻔한 것
- [x] 4주차: Dockerfile(멀티스테이지), 전체 compose, 컨테이너 헬스체크 (12/29)
- [x] 12/30 EC2 수동 배포와 외부에서 API 흐름 확인 (배포 12/29, 확인 12/30)
- [x] CD(GHCR → SSM → EC2, NFR-05, [#58](https://github.com/yuseon7667/dataGate/pull/58)). 12/30 머지로 첫 자동 배포 성공. 이미지 빌드 약 2분 20초, 서버 교체와 확인 약 40초. 배포 뒤 `smoke-test.ps1` 25개 성공
  - 되돌리기는 로컬의 가짜 서버에서만 확인했다. EC2에서는 아직 일부러 실패시켜 보지 않음
- [ ] HTTPS (도메인을 정한 뒤). 그전에는 가짜 데이터만 쓴다
- [x] EC2에서 배치 크기와 다운로드 시간 재측정 (12/30, `scripts/ec2-perf.sh`, README). 배치 크기 5,000 유지
  - 측정 직후 메모리: 앱 492MB, MySQL 277MB, 여유 643MB / 1.9GB, 스왑 328MB 사용. `-Xmx512m`은 그대로 둔다
- [x] 머지된 원격 브랜치 정리 (12/17): 11개 삭제. 머지된 PR의 head와 브랜치 끝이 같은지 확인한 뒤 지웠다. `feat/fr-04-csv-upload`의 머지 후 커밋(handoff 메모)은 ai-log로 옮기고 지움

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/7 | 기본 프로필은 `local`, 운영은 `SPRING_PROFILES_ACTIVE=prod`로 명시 | 프로필을 깜빡해도 운영 DB에 붙지 않게 |
| 12/7 | 스키마는 Flyway만 관리, Hibernate는 `validate` | 엔티티와 스키마 불일치를 시작 시점에 잡는다 |
| 12/7 | JPA 학습 코드(`com.datagate.study`)는 `study/jpa` 로컬 브랜치와 stash에 두고 main에 넣지 않는다 | `study_member` 테이블이 없어 validate가 실패했다 |
| 12/7 | FR이 아닌 설정·잡무 커밋은 요구사항 ID 없이 `chore:` | 사용자 결정 |
| 12/8 | 통합 테스트는 `@DataJpaTest` 대신 `@SpringBootTest` + `@Transactional` | 새 의존성을 추가하지 않으려고 |
| 12/9 | CI는 DB 비밀값 없이 Testcontainers로 돌린다. 테스트 JWT 키는 테스트 yml에 고정값 | GitHub Secrets 없이도 PR마다 테스트가 돈다 |
| - | PR은 CI가 초록색이 된 뒤 Squash and merge | #14가 CI 전에 머지된 일이 있었다 |
| 12/17 | Commons CSV 1.14.1 추가 | FR-04 CSV 파싱. 따옴표 안 쉼표·줄바꿈 처리, 스트리밍. 사용자 승인 |
| 12/17 | `rewriteBatchedStatements`는 JDBC URL이 아니라 hikari `data-source-properties`에 | 한 곳에서 모든 프로필·테스트에 적용. 10만 행 적재 약 39초 → 약 4초 |
| 12/17 | multipart 한도 50MB, 초과 413 | 기본 1MB로는 10만 행 CSV를 못 받는다 |
| 12/17 | 성능 테스트는 `@Tag("perf")` + `perfTest` 태스크로 분리 | 약 5분 걸려서 `./gradlew test`·CI에 넣지 않는다 |
| 12/17 | 트랜잭션 매니저를 `TenantFilterJpaTransactionManager`로 교체 (FR-03) | OSIV가 꺼져 있어 세션이 트랜잭션 시작 때 생긴다. 테넌트 필터를 켜는 지점을 한 곳으로 |
| 12/29 | compose 파일 하나에 `app` 프로필 | 평소 `docker compose up -d`는 그대로 MySQL·Redis만 띄운다 |
| 12/29 | 컨테이너 헬스체크는 `/actuator/health/readiness` (Boot 4.2에서 기본으로 켜져 있음) | `/actuator/health`는 Redis가 죽으면 503이라 FR-09 fail-open과 어긋난다. 대가: 실행 중 MySQL 장애는 못 잡는다 |
| 12/29 | 앱 컨테이너에 `TZ=Asia/Seoul` | `LocalDateTime.now(clock)`이 서버 시간대를 쓴다. EC2 운영 compose에도 꼭 넣는다 |
| 12/29 | 힙 `-Xmx512m`으로 시작 | EC2 t3.small(2GB)에 MySQL·Redis와 같이 뜬다. 배포 뒤 조정 |
| 12/29 | EC2는 디스크 30GB, 앱 포트(80)만 공개, SSH는 내 IP만, Swagger 공개 | 사용자 결정. 포트폴리오를 보는 사람이 API를 바로 확인할 수 있게 |
| 12/29 | 서버에서 빌드하지 않는다. 12/30은 이미지를 파일로 전송, 1/2부터 GHCR | 메모리 2GB에서 Gradle 빌드는 빠듯하다 |
| 12/30 | 배포 명령은 AWS SSM + GitHub OIDC로 보낸다 | 22번 포트를 더 열지 않고, AWS 키를 GitHub에 저장하지 않는다. 서버에 GitHub 러너를 두는 방식은 메모리 부담과 공개 저장소의 PR 코드 실행 위험 때문에 뺐다 |
| 12/30 | 이미지는 태그가 아니라 다이제스트로 배포하고 `.env`의 `APP_IMAGE`에 기록 | 앱이 그대로면 재시작하지 않고, 서버에서 `docker compose up`을 직접 해도 배포된 버전이 뜬다 |
| 12/30 | 서버가 꺼져 있으면 배포를 건너뛰고 성공으로 끝낸다 | 비용 때문에 서버를 자주 끈다. 켠 뒤 Run workflow로 배포 |
| 12/29 | 운영 MySQL 헬스체크는 `127.0.0.1`(TCP) | `localhost`(소켓)는 첫 기동 때 초기화용 임시 서버에도 성공해 앱이 너무 일찍 뜰 수 있다 |

## 관련 파일 / 테이블

- 테이블: `flyway_schema_history` (Flyway가 관리. 직접 수정하지 않는다)
- `build.gradle`, `docker-compose.yml`, `.env.example`, `.github/workflows/ci.yml`
- `src/main/resources/application.yml`, `application-local.yml`, `application-prod.yml`
- `src/test/resources/application-test.yml`
- `src/main/java/com/datagate/common/common/BaseTimeEntity.java`
- `src/main/java/com/datagate/common/config/JpaAuditingConfig.java`
- `src/main/java/com/datagate/common/error/` (`BusinessException`, `ErrorResponse`, `GlobalExceptionHandler` 등)
- `src/test/java/com/datagate/TestcontainersConfiguration.java`
- `src/test/java/com/datagate/DataGateApplicationTests.java` (4개)
- `docs/ai-log.md`

## 주의사항

- Windows에서 커밋하면 `gradlew` 실행 권한이 빠질 수 있다. `git update-index --chmod=+x gradlew`로 고쳤다 (CI `Permission denied`)
- 통합 테스트는 Docker Desktop이 켜져 있어야 한다. 꺼져 있으면 `DockerClientProviderStrategy` 예외로 전부 실패한다
- `default_batch_fetch_size: 100`이 데이터셋 목록 N+1 해결책이다 (NFR-02, 쿼리 2 + N → 3). 지우거나 낮추면 `DatasetListQueryCountTest`가 잡는다. N+1 재현은 설정 파일이 아니라 `DatasetListNPlusOneTest`처럼 테스트 컨텍스트 properties로 낮춘다
- `hibernate.query.fail_on_pagination_over_collection_fetch: true`라서 메모리 페이징이 생기는 쿼리(컬렉션 fetch join + 페이징 중 서브쿼리로 못 내리는 경우)는 예외가 난다. Hibernate 7.4 + MySQL은 보통 derived table로 DB 페이징한다 (`DatasetListFetchStrategyTest`)
- `ddl-auto: validate`라서 엔티티만 바꾸고 마이그레이션을 빠뜨리면 앱과 모든 통합 테스트가 시작 단계에서 실패한다. 이미 적용된 V 파일은 고치지 말고 새 버전을 추가한다
- `com.datagate.study` 코드를 main에 섞으면 `study_member` 테이블이 없어 validate가 실패한다
- `application-test.yml`의 JWT 키는 테스트 전용 고정값이다. local·prod에 복사하지 않는다
- `common/` 아래(에러 응답, 보안 설정, `BaseTimeEntity`, `tenant`)는 모든 기능이 쓴다. 바꾸면 전체 테스트를 돌려 다른 기능 영향을 확인한다
- `PlatformTransactionManager` 빈을 새로 정의하지 않는다. 정의하면 `TenantFilterJpaTransactionManager`가 빠져 테넌트 필터가 꺼진다 (`TenantFilterTest.usesTenantFilterTransactionManager`가 잡는다)
- `rewriteBatchedStatements` 설정을 지우거나 프로필에서 덮어쓰면 대량 적재가 약 10배 느려진다. `DataRowJdbcRepositoryTest.batchIsRewrittenToSingleStatement`가 잡는다
- 업로드 한도(413)는 Tomcat이 검사해서 MockMvc로는 재현되지 않는다. 실제 서버(RANDOM_PORT) 테스트가 필요하다
- 테스트에서 `@TestPropertySource`나 `properties`로 설정을 바꾸면 Spring 컨텍스트가 따로 뜬다(느려짐). 꼭 필요한 곳에만 쓴다 (현재: 업로드 서비스 batch-size 2, 업로드 한도 1KB, perf rewrite 끔)
- `perfTest` 숫자는 로컬 Windows + Docker Desktop 기준이라 DB 왕복 비용이 운영보다 크다. 운영 기준 값은 서버에서 `scripts/ec2-perf.sh`로 잰다 (재는 동안 운영 앱이 멈춘다)
