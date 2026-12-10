package com.datagate.auth.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.error.AuthenticationFailedException;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.member.infra.MemberRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.tenant.infra.TenantRepository;
import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 회원가입·로그인·토큰 검증을 HTTP 요청부터 MySQL(Testcontainers)까지 통과시켜 확인한다 (FR-01).
 * 각 테스트는 @Transactional로 끝나면 롤백된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
class AuthControllerTest {

    private static final String PASSWORD = "password1234";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    MemberRepository memberRepository;

    @Autowired
    PasswordEncoder passwordEncoder;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    EntityManager em;

    // ---------- 회원가입 ----------

    @Test
    @DisplayName("가입하면 201, 테넌트(FREE)와 OWNER 회원이 생기고 비밀번호는 해시로 저장된다")
    void signup() throws Exception {
        signup("acme", "Owner@Acme.io", PASSWORD)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.tenantCode").value("acme"))
                .andExpect(jsonPath("$.tenantId").isNumber())
                .andExpect(jsonPath("$.memberId").isNumber());

        Tenant tenant = tenantRepository.findByCode("acme").orElseThrow();
        Member owner = memberRepository.findByTenantIdAndEmail(tenant.getId(), "owner@acme.io").orElseThrow();
        assertThat(tenant.getPlan()).isEqualTo(TenantPlan.FREE);
        assertThat(owner.getRole()).isEqualTo(MemberRole.OWNER);
        assertThat(owner.getPasswordHash()).isNotEqualTo(PASSWORD).startsWith("$2");
        assertThat(passwordEncoder.matches(PASSWORD, owner.getPasswordHash())).isTrue();
    }

    @Test
    @DisplayName("이미 있는 테넌트 code로 가입하면 409 (대소문자만 달라도 같은 code)")
    void signupDuplicateCode() throws Exception {
        signup("acme", "a@acme.io", PASSWORD).andExpect(status().isCreated());

        signup("ACME", "b@acme.io", PASSWORD)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE"));
    }

    @Test
    @DisplayName("비밀번호 8자와 64자는 가입된다")
    void signupPasswordLengthBoundaryAllowed() throws Exception {
        signup("pw-min", "a@d.io", "a".repeat(8)).andExpect(status().isCreated());
        signup("pw-max", "a@d.io", "a".repeat(64)).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("비밀번호 7자, 65자는 400")
    void signupPasswordLengthBoundaryRejected() throws Exception {
        signup("pw-short", "a@d.io", "a".repeat(7))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        signup("pw-long", "a@d.io", "a".repeat(65))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("이메일 형식이 틀리면 400")
    void signupInvalidEmail() throws Exception {
        signup("acme", "not-an-email", PASSWORD).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("테넌트 code 형식이 틀리면 400")
    void signupInvalidTenantCode() throws Exception {
        signup("ac_me", "a@acme.io", PASSWORD)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    // ---------- 로그인 ----------

    @Test
    @DisplayName("로그인하면 Bearer 토큰과 유효 시간(3600초)을 준다. code·이메일 대소문자는 무시한다")
    void login() throws Exception {
        signup("acme", "owner@acme.io", PASSWORD).andExpect(status().isCreated());

        login(" ACME ", "OWNER@acme.io", PASSWORD)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(3600))
                .andExpect(jsonPath("$.accessToken").isString());
    }

    @Test
    @DisplayName("비밀번호 틀림, 없는 이메일, 없는 테넌트, 형식이 틀린 code는 모두 같은 메시지의 401")
    void loginFailuresLookTheSame() throws Exception {
        signup("acme", "owner@acme.io", PASSWORD).andExpect(status().isCreated());

        expectLoginFailure(login("acme", "owner@acme.io", "wrong-password"));
        expectLoginFailure(login("acme", "nobody@acme.io", PASSWORD));
        expectLoginFailure(login("no-such-tenant", "owner@acme.io", PASSWORD));
        expectLoginFailure(login("a_", "owner@acme.io", PASSWORD));
    }

    @Test
    @DisplayName("다른 테넌트 code로는 로그인할 수 없다")
    void loginWithOtherTenantCode() throws Exception {
        signup("acme", "owner@acme.io", PASSWORD).andExpect(status().isCreated());
        signup("globex", "other@globex.io", PASSWORD).andExpect(status().isCreated());

        expectLoginFailure(login("globex", "owner@acme.io", PASSWORD));
    }

    @Test
    @DisplayName("INACTIVE 회원은 비밀번호가 맞아도 401")
    void loginInactiveMember() throws Exception {
        signup("acme", "owner@acme.io", PASSWORD).andExpect(status().isCreated());
        // 상태 변경 도메인 메서드가 아직 없으므로 테스트에서만 SQL로 바꾼다
        jdbcTemplate.update("UPDATE member SET status = 'INACTIVE' WHERE email = 'owner@acme.io'");
        em.clear(); // 1차 캐시에 남은 ACTIVE 엔티티 대신 DB 값을 읽게 한다

        expectLoginFailure(login("acme", "owner@acme.io", PASSWORD));
    }

    @Test
    @DisplayName("SUSPENDED 테넌트의 회원은 401")
    void loginSuspendedTenant() throws Exception {
        signup("acme", "owner@acme.io", PASSWORD).andExpect(status().isCreated());
        jdbcTemplate.update("UPDATE tenant SET status = 'SUSPENDED' WHERE code = 'acme'");
        em.clear();

        expectLoginFailure(login("acme", "owner@acme.io", PASSWORD));
    }

    @Test
    @DisplayName("필수값이 비어 있으면 400")
    void loginBlankField() throws Exception {
        login("acme", "", PASSWORD).andExpect(status().isBadRequest());
    }

    // ---------- 토큰 검증 ----------

    @Test
    @DisplayName("토큰 없이 /api/auth/me를 부르면 401")
    void meWithoutToken() throws Exception {
        mockMvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("위조된 토큰으로 /api/auth/me를 부르면 401")
    void meWithInvalidToken() throws Exception {
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer not.a.jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("로그인 토큰으로 /api/auth/me를 부르면 memberId, tenantId, role을 돌려준다")
    void meWithToken() throws Exception {
        String signupBody = signup("acme", "owner@acme.io", PASSWORD)
                .andReturn().getResponse().getContentAsString();
        Number tenantId = JsonPath.read(signupBody, "$.tenantId");
        Number memberId = JsonPath.read(signupBody, "$.memberId");

        String loginBody = login("acme", "owner@acme.io", PASSWORD)
                .andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(loginBody, "$.accessToken");

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberId").value(memberId.longValue()))
                .andExpect(jsonPath("$.tenantId").value(tenantId.longValue()))
                .andExpect(jsonPath("$.role").value("OWNER"));
    }

    // ---------- helpers ----------

    private ResultActions signup(String tenantCode, String email, String password) throws Exception {
        String body = """
                {"tenantName":"테스트 테넌트","tenantCode":"%s","email":"%s","password":"%s"}
                """.formatted(tenantCode, email, password);
        return mockMvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions login(String tenantCode, String email, String password) throws Exception {
        String body = """
                {"tenantCode":"%s","email":"%s","password":"%s"}
                """.formatted(tenantCode, email, password);
        return mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static void expectLoginFailure(ResultActions result) throws Exception {
        result.andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"))
                .andExpect(jsonPath("$.message").value(AuthenticationFailedException.MESSAGE));
    }
}
