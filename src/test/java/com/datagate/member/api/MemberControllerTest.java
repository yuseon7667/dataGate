package com.datagate.member.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.error.ForbiddenException;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.member.infra.MemberRepository;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.infra.TenantRepository;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 역할별 권한 (FR-02). 가입·로그인 API로 실제 토큰을 받아 OWNER/ADMIN/VIEWER 각각으로 요청한다.
 * 각 테스트는 @Transactional로 끝나면 롤백된다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
@Transactional
class MemberControllerTest {

    private static final String PASSWORD = "password1234";
    private static final String TENANT_CODE = "acme";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    TenantRepository tenantRepository;

    @Autowired
    MemberRepository memberRepository;

    /** acme 테넌트의 역할별 토큰 */
    private final Map<MemberRole, String> tokens = new EnumMap<>(MemberRole.class);

    @BeforeEach
    void setUp() throws Exception {
        signup(TENANT_CODE, "owner@acme.io");
        tokens.put(MemberRole.OWNER, login(TENANT_CODE, "owner@acme.io"));

        createMember(tokens.get(MemberRole.OWNER), "admin@acme.io", MemberRole.ADMIN).andExpect(status().isCreated());
        createMember(tokens.get(MemberRole.OWNER), "viewer@acme.io", MemberRole.VIEWER).andExpect(status().isCreated());
        tokens.put(MemberRole.ADMIN, login(TENANT_CODE, "admin@acme.io"));
        tokens.put(MemberRole.VIEWER, login(TENANT_CODE, "viewer@acme.io"));
    }

    @ParameterizedTest(name = "{0}이 {1} 회원 추가 → {2}")
    @CsvSource({
            "OWNER,  OWNER,  403",
            "OWNER,  ADMIN,  201",
            "OWNER,  VIEWER, 201",
            "ADMIN,  OWNER,  403",
            "ADMIN,  ADMIN,  403",
            "ADMIN,  VIEWER, 201",
            "VIEWER, OWNER,  403",
            "VIEWER, ADMIN,  403",
            "VIEWER, VIEWER, 403"
    })
    @DisplayName("역할별 회원 추가 권한 (3x3 전체를 실제 토큰으로)")
    void roleMatrix(MemberRole actor, MemberRole target, int expectedStatus) throws Exception {
        String email = "new-" + target.name().toLowerCase() + "@acme.io";

        ResultActions result = createMember(tokens.get(actor), email, target)
                .andExpect(status().is(expectedStatus));

        Long tenantId = tenantRepository.findByCode(TENANT_CODE).orElseThrow().getId();
        if (expectedStatus == 201) {
            result.andExpect(jsonPath("$.email").value(email))
                    .andExpect(jsonPath("$.role").value(target.name()));
            assertThat(memberRepository.findByTenantIdAndEmail(tenantId, email)).isPresent();
        } else {
            result.andExpect(jsonPath("$.code").value("FORBIDDEN"))
                    .andExpect(jsonPath("$.message").value(ForbiddenException.MESSAGE));
            assertThat(memberRepository.findByTenantIdAndEmail(tenantId, email)).isEmpty();
        }
    }

    @Test
    @DisplayName("토큰 없이 회원을 추가하면 401")
    void withoutToken() throws Exception {
        mockMvc.perform(post("/api/members").contentType(MediaType.APPLICATION_JSON)
                        .content(body("x@acme.io", PASSWORD, "VIEWER")))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("위조된 토큰으로 회원을 추가하면 401")
    void withInvalidToken() throws Exception {
        createMember("not.a.jwt", "x@acme.io", MemberRole.VIEWER).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("추가된 회원은 요청자의 테넌트에 소속되고, 받은 초기 비밀번호로 로그인할 수 있다")
    void createdMemberBelongsToActorTenantAndCanLogin() throws Exception {
        // 다른 테넌트를 하나 더 만들어 둔다
        signup("globex", "owner@globex.io");

        createMember(tokens.get(MemberRole.OWNER), "New.Member@ACME.io", MemberRole.VIEWER)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("new.member@acme.io"));

        Tenant acme = tenantRepository.findByCode(TENANT_CODE).orElseThrow();
        Tenant globex = tenantRepository.findByCode("globex").orElseThrow();
        Member created = memberRepository.findByTenantIdAndEmail(acme.getId(), "new.member@acme.io").orElseThrow();
        assertThat(created.getTenant().getId()).isEqualTo(acme.getId());
        assertThat(memberRepository.findByTenantIdAndEmail(globex.getId(), "new.member@acme.io")).isEmpty();

        assertThat(login(TENANT_CODE, "new.member@acme.io")).isNotBlank();
    }

    @Test
    @DisplayName("같은 테넌트에 이미 있는 이메일이면 409 (대소문자만 달라도 중복)")
    void duplicateEmailInSameTenant() throws Exception {
        createMember(tokens.get(MemberRole.OWNER), "VIEWER@acme.io", MemberRole.VIEWER)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE"));
    }

    @Test
    @DisplayName("다른 테넌트에 있는 이메일은 우리 테넌트에 추가할 수 있다")
    void sameEmailInOtherTenant() throws Exception {
        signup("globex", "owner@globex.io");
        String globexOwner = login("globex", "owner@globex.io");

        createMember(globexOwner, "viewer@acme.io", MemberRole.VIEWER).andExpect(status().isCreated());
    }

    @Test
    @DisplayName("비밀번호 8자는 허용하고 7자는 400")
    void passwordLengthBoundary() throws Exception {
        String owner = tokens.get(MemberRole.OWNER);
        mockMvc.perform(post("/api/members").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON).content(body("pw8@acme.io", "a".repeat(8), "VIEWER")))
                .andExpect(status().isCreated());
        mockMvc.perform(post("/api/members").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON).content(body("pw7@acme.io", "a".repeat(7), "VIEWER")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    @Test
    @DisplayName("이메일 형식 오류, role 누락, 없는 role 값은 400")
    void invalidInput() throws Exception {
        String owner = tokens.get(MemberRole.OWNER);
        mockMvc.perform(post("/api/members").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON).content(body("not-an-email", PASSWORD, "VIEWER")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/members").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"a@acme.io\",\"password\":\"" + PASSWORD + "\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/members").header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON).content(body("a@acme.io", PASSWORD, "SUPERUSER")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
    }

    // ---------- helpers ----------

    private void signup(String tenantCode, String email) throws Exception {
        String body = """
                {"tenantName":"테스트 테넌트","tenantCode":"%s","email":"%s","password":"%s"}
                """.formatted(tenantCode, email, PASSWORD);
        mockMvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
    }

    private String login(String tenantCode, String email) throws Exception {
        String body = """
                {"tenantCode":"%s","email":"%s","password":"%s"}
                """.formatted(tenantCode, email, PASSWORD);
        String response = mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.accessToken");
    }

    private ResultActions createMember(String token, String email, MemberRole role) throws Exception {
        return mockMvc.perform(post("/api/members")
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body(email, PASSWORD, role.name())));
    }

    private static String body(String email, String password, String role) {
        return """
                {"email":"%s","password":"%s","role":"%s"}
                """.formatted(email, password, role);
    }
}
