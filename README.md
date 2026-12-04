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
./gradlew bootRun             # DB_USERNAME, DB_PASSWORD 환경변수 필요
```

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
