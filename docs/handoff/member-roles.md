# 회원 역할별 권한 (FR-02)

- 기준일: 2026-12-11 (main `23e0e5a`)
- 관련 PR: [#14](https://github.com/yuseon7667/dataGate/pull/14) V1 스키마(member.role), [#16](https://github.com/yuseon7667/dataGate/pull/16) 역할별 회원 추가 권한
- 이슈: [#2](https://github.com/yuseon7667/dataGate/issues/2) [FR-02] 테넌트와 역할 — **완료로 닫음**
- 일정: 1주차 12/10

## 목표

테넌트 안에서 OWNER / ADMIN / VIEWER 역할에 따라 회원을 추가할 수 있는 사람과 줄 수 있는 역할을 제한한다. 아무도 자기보다 높거나 같은 권한(OWNER)을 만들 수 없게 해서 권한 상승을 막는다.

## 완료된 것

### 역할 규칙 (`MemberRole`)
- `canManageMembers()`: OWNER, ADMIN만 true
- `canGrant(target)`: 줄 수 있는 역할

| 요청자 \ 부여할 역할 | OWNER | ADMIN | VIEWER |
| --- | --- | --- | --- |
| OWNER | ❌ | ✅ | ✅ |
| ADMIN | ❌ | ❌ | ✅ |
| VIEWER | ❌ | ❌ | ❌ |

OWNER는 가입할 때만 생긴다(테넌트당 1명). null은 거부.

### API
| 메서드 | 경로 | 권한 | 응답 |
| --- | --- | --- | --- |
| POST | `/api/members` | OWNER, ADMIN | 201 `{memberId, email, role}` |

- 요청: `{email, password, role}`. password는 추가하는 사람이 정하는 초기 비밀번호(8~64자, BCrypt)
- 테넌트는 요청 본문이 아니라 토큰의 `tenantId`에서만 가져온다
- 권한 검사 2단계
  1. `@PreAuthorize("hasAnyRole('OWNER','ADMIN')")`: VIEWER를 컨트롤러 진입 전에 막는다 (`@EnableMethodSecurity`)
  2. `MemberRole.canGrant`: 요청한 role을 줄 수 있는지 서비스에서 확인
- 에러
  - 401: 토큰 없음·위조
  - 403 `FORBIDDEN`: `ForbiddenException`과 `@PreAuthorize`의 `AccessDeniedException`을 같은 형식으로
  - 409 `DUPLICATE`: 같은 테넌트에 이미 있는 이메일(대소문자 무시)
  - 400 `INVALID_INPUT`: 검증 실패, 잘못된 JSON, 없는 role 값(`HttpMessageNotReadableException`)

### 테스트
- `MemberRoleTest` 13개: canGrant 3×3, null, canManageMembers
- `MemberControllerTest` 16개: 가입·로그인 API로 실제 토큰을 받아 3×3 전체, 401, 요청자 테넌트 소속·로그인 가능, 중복 409, 다른 테넌트 허용, 비밀번호 7·8자 경계, 입력 오류 400

## 남은 것

- [ ] 회원 목록·단건 조회 API: 테넌트 필터(FR-03)가 12/17에 `Member`에도 적용됐다. 이제 만들 수 있다. 단건 조회는 `findById`가 아니라 필터가 걸리는 JPQL로 (`tenant-isolation.md` 주의사항)
- [ ] 회원 비활성화·역할 변경 API: 1개월 차 일정에 없다. 만들면 "비활성 회원의 토큰이 만료 전까지 유효한" 한계를 함께 다룬다
- [ ] 2개월 차 결함 주입 실험 후보: 권한 검사가 2단계라서 **한쪽만 지워져도 테스트가 실패하지 않는다** (VIEWER는 두 단계 모두에서 같은 403). 지금은 이중 방어로 두고, 각 단계를 따로 확인하는 테스트는 추가하지 않았다

## 결정사항

| 날짜 | 결정 | 이유 |
| --- | --- | --- |
| 12/10 | 이번에는 `POST /api/members` 하나만 만든다 | 테넌트 필터 전에는 테넌트 소유 엔티티의 조회 API를 만들지 않는다 (CLAUDE.md 테넌트 격리 규칙) |
| 12/10 | 부여 규칙: OWNER → ADMIN·VIEWER, ADMIN → VIEWER, OWNER는 부여 불가 | 권한 상승 방지 |
| 12/10 | 초기 비밀번호는 추가하는 사람이 요청에 넣는다 | 이메일 초대는 1개월 차 범위 밖 |
| 12/10 | 403 응답도 공통 `{code, message}` 형식으로 맞춘다 | 처리하지 않으면 Security가 본문 없는 403을 준다 |
| 12/10 | `@Valid`가 `@PreAuthorize`보다 먼저 실행되는 것은 그대로 둔다 | VIEWER가 잘못된 본문을 보내면 400을 받지만 권한 정보가 새지 않는다 |

## 관련 파일 / 테이블

- 테이블: `member` (`role` 컬럼, V1)
- `src/main/java/com/datagate/member/domain/MemberRole.java`
- `src/main/java/com/datagate/member/application/MemberService.java`
- `src/main/java/com/datagate/member/api/MemberController.java`, `member/api/dto/MemberCreateRequest.java`, `MemberCreateResponse.java`
- `src/main/java/com/datagate/member/infra/MemberRepository.java` (`existsByTenantIdAndEmail`)
- `src/main/java/com/datagate/common/error/ForbiddenException.java`, `GlobalExceptionHandler.java`
- `src/main/java/com/datagate/common/config/SecurityConfig.java` (`@EnableMethodSecurity`)
- 테스트: `member/domain/MemberRoleTest`, `member/api/MemberControllerTest`

## 주의사항

- 권한 검사가 `@PreAuthorize`와 `MemberRole.canGrant` 2단계다. 한쪽만 지워져도 지금 테스트는 통과하므로, 고칠 때 두 단계가 모두 남아 있는지 직접 확인한다
- OWNER는 가입으로만 생긴다. OWNER를 부여하거나 바꾸는 경로를 새로 만들지 않는다
- `@Valid`가 `@PreAuthorize`보다 먼저 실행된다. 403을 확인하는 테스트는 본문을 올바르게 보내야 400이 아니라 403이 나온다
- 새 관리 API에 `@PreAuthorize`를 쓰면 403 응답이 공통 `{code, message}` 형식으로 나오는지 테스트로 확인한다 (`GlobalExceptionHandler`의 `AccessDeniedException` 처리)
- 데이터셋 생성 API(FR-04)도 같은 방식(OWNER·ADMIN, VIEWER 403)을 재사용한다. 역할 규칙을 바꾸면 `dataset` 테스트도 영향을 받는다
