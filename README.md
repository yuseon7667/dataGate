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
```

## 측정 수치

(작성 예정)

## 비용

(작성 예정)
