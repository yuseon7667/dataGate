# 인증: 회원가입·로그인 (FR-01)

- 기준일: 2026-12-17 (main `9d56019`, FR-03 반영: TenantContextFilter·로그인과 테넌트 필터, PR [#22](https://github.com/yuseon7667/dataGate/pull/22))
- 관련 PR: [#14](https://github.com/yuseon7667/dataGate/pull/14) V1 스키마(tenant·member), [#15](https://github.com/yuseon7667/dataGate/pull/15) 회원가입·로그인 API
- 이슈: [#1](https://github.com/yuseon7667/dataGate/issues/1) [FR-01] 회원가입·로그인 — **완료로 닫음**
- 일정: 1주차 12/8 ~ 12/10

## 목표

회원가입으로 테넌트와 OWNER를 함께 만들고, 로그인하면 JWT를 발급한다. 이후 모든 API는 토큰의 `sub`(memberId)·`tenantId`·`role`만 믿고 동작한다. 로그인 실패 응답으로 가입 여부를 추측할 수 없어야 한다.

## 완료된 것

### 스키마 (V1, V2)
- `tenant`: id, name(100), **code(30, UNIQUE `uk_tenant_code`)**, plan, status(기본 ACTIVE), created_at, updated_at
- `member`: id, tenant_id(FK), email(255), password_hash, role, status(기본 ACTIVE), created_at, updated_at, UNIQUE `(tenant_id, email)`
- enum은 `@Enumerated(STRING)`, DB 컬럼은 VARCHAR

### 도메인
- `Tenant`: code는 strip + 소문자로 정규화, 형식 `^[a-z0-9](?:[a-z0-9-]{1,28})[a-z0-9]$` (3~30자)
- `Member`: email은 strip + 소문자로 정규화. Tenant와 단방향 `@ManyToOne(LAZY)`
- `TenantPlan`, `TenantStatus`(ACTIVE/SUSPENDED/WITHDRAWN), `MemberStatus`(ACTIVE/INACTIVE)

### API
| 메서드 | 경로 | 인증 | 응답 |
| --- | --- | --- | --- |
| POST | `/api/auth/signup` | 없음 | 201 `{tenantId, tenantCode, memberId}`. 테넌트를 FREE 요금제로 만들고 가입자는 OWNER |
| POST | `/api/auth/login` | 없음 | 200 `{accessToken, tokenType: "Bearer", expiresIn}` |
| GET | `/api/auth/me` | Bearer | 200 `{memberId, tenantId, role}` |

- 가입 검증: tenantName 100자 이하, email 형식·255자 이하, password 8~64자
- 로그인 요청: tenantCode + email + password (email이 테넌트 안에서만 유일하므로 code로 테넌트를 먼저 찾는다)

### JWT
- 스타터: `spring-boot-starter-security-oauth2-resource-server` (Boot 4 이름)
- HS256. `NimbusJwtEncoder` / `NimbusJwtDecoder.withSecretKey`
- claim: `sub`(memberId), `tenantId`, `role`. 유효 시간 1시간 (`jwt.access-token-validity`)
- 만료 여유 시간 0초 (`JwtTimestampValidator(Duration.ZERO)` + 주입한 `Clock`)
- `JwtAuthenticationConverter`가 role claim을 `ROLE_` 접두사 권한으로 바꾼다
- 서명 키(`JWT_SECRET`)는 32바이트 이상이어야 하고 `.env`/GitHub Secrets로만 넣는다

### 보안
- 비밀번호 BCrypt
- 로그인 실패는 이유(테넌트 없음·비활성, 회원 없음·비활성, 비밀번호 틀림)와 상관없이 같은 401 메시지
- 회원이 없을 때도 가짜 해시로 비교해 응답 시간 차이를 줄인다
- `SignupRequest`, `LoginRequest`의 `toString()`은 비밀번호를 가린다
- 열린 경로: health, Swagger, POST signup/login, `/error`. 나머지는 인증 필요 (없거나 위조된 토큰은 401)
- 12/17 (FR-03): Bearer 인증 뒤 `TenantContextFilter`가 `tenantId` 클레임으로 TenantContext를 채운다. 클레임이 없는 토큰은 401 `AUTHENTICATION_FAILED`
  - 가입·로그인은 인증 전이라 TenantContext가 비어 있고 테넌트 필터가 꺼진다
  - 로그인의 `findByTenantIdAndEmail`은 tenantId 조건을 직접 건다
  - 같은 이메일이 두 테넌트에 있어도 각자 자기 테넌트 토큰을 받는 것을 확인 (`TenantIsolationIntegrationTest`)

### 테스트
- `AuthControllerTest` 15개, `JwtTokenProviderTest` 5개, `TenantTest` 20개, `MemberTest` 10개, `MemberRepositoryTest` 8개
- 테스트 로그에 비밀번호·서명 키 노출 0건 확인

## 남은 것

- [ ] (알려진 한계) 회원이나 테넌트가 비활성화돼도 이미 발급된 토큰은 만료(1시간) 전까지 유효하다. 상태 변경 API가 생기면 다시 검토
- [ ] 리프레시 토큰, 로그아웃(토큰 폐기), 비밀번호 변경은 1개월 차 범위에서 계획하지 않았다
- [ ] `.env`의 `JWT_SECRET`은 사용자가 직접 넣는다 (Claude는 값을 만들거나 보지 않는다)
- [ ] 4주차 배포 때 GitHub Secrets / EC2 환경변수에 `JWT_SECRET` 등록

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/8 | 테이블·컬럼은 Notion ERD 3-1, 3-2를 따른다 | ERD가 기준 |
| 12/9 | tenant에 `code` 컬럼 추가(V2) | email이 테넌트 안에서만 유일해서 로그인 때 테넌트를 특정해야 한다 |
| 12/9 | email·code는 소문자로 정규화해서 저장 | DB collation(`utf8mb4_unicode_ci`)이 대소문자를 무시하므로 앱도 같은 기준 |
| 12/9 | 가입하면 FREE 요금제 + OWNER | 테넌트당 OWNER 1명은 가입으로만 생긴다 |
| 12/9 | 로그인 실패는 같은 401, 가짜 해시 비교 | 가입 여부 추측 방지 |
| 12/9 | JWT 만료 여유 시간 0초, Clock 주입 | 만료 경계값을 테스트로 정확히 확인하려고 |

## 관련 파일 / 테이블

- 테이블: `tenant`, `member`
- `src/main/resources/db/migration/V1__create_tenant_and_member.sql`, `V2__add_tenant_code.sql`
- `src/main/java/com/datagate/tenant/domain/` (`Tenant`, `TenantPlan`, `TenantStatus`)
- `src/main/java/com/datagate/tenant/infra/TenantRepository.java`
- `src/main/java/com/datagate/member/domain/` (`Member`, `MemberStatus`)
- `src/main/java/com/datagate/member/infra/MemberRepository.java`
- `src/main/java/com/datagate/auth/api/AuthController.java`, `auth/api/dto/` (5개)
- `src/main/java/com/datagate/auth/application/AuthService.java`, `JwtTokenProvider.java`
- `src/main/java/com/datagate/common/config/JwtConfig.java`, `JwtProperties.java`, `SecurityConfig.java`
- `src/main/java/com/datagate/common/error/AuthenticationFailedException.java`, `DuplicateException.java`
- 테스트: `auth/api/AuthControllerTest`, `auth/application/JwtTokenProviderTest`, `tenant/domain/TenantTest`, `member/domain/MemberTest`, `member/infra/MemberRepositoryTest`

## 주의사항

- 테넌트는 항상 토큰 claim(`JwtConfig.TENANT_ID_CLAIM`)에서 꺼낸다. 요청 본문이나 경로로 tenantId를 받는 API를 만들지 않는다
  - FR-03 이후 기존 데이터를 다루는 서비스는 `TenantContext`(같은 클레임에서 채워짐)를 쓴다
- 로그인 경로는 테넌트 필터가 꺼진 상태로 실행된다. 로그인에서 Member를 찾는 쿼리는 tenantId 조건을 직접 걸어야 한다. 조건을 빼면 다른 테넌트의 같은 이메일이 섞인다
- 로그인 실패는 이유와 상관없이 같은 401 메시지·같은 흐름이어야 한다. 실패 이유별로 메시지나 조기 return을 추가하면 가입 여부가 드러난다 (가짜 해시 비교도 지우지 않는다)
- email·tenant code는 소문자로 정규화해서 저장한다. 조회할 때도 정규화된 값으로 찾아야 한다
- 비밀번호를 담는 DTO를 새로 만들면 `toString()`에서 비밀번호를 가린다. 로그에 비밀번호·토큰·서명 키를 남기지 않는다
- JWT 만료 여유 시간이 0초이고 `Clock`을 주입받는다. 시간 관련 테스트는 `Clock`을 고정해서 쓴다
- 비활성화된 회원·테넌트의 토큰은 만료 전까지 유효하다 (알려진 한계, "남은 것" 참고)
