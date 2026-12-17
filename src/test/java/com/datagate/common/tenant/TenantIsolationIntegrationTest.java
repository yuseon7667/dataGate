package com.datagate.common.tenant;

import com.datagate.TestcontainersConfiguration;
import com.datagate.common.config.JwtConfig;
import com.datagate.member.domain.MemberRole;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 다른 테넌트 데이터 접근 차단 (FR-03 완료 기준: 다른 테넌트 데이터 조회 시 404).
 * 가입·로그인 API로 실제 토큰을 받아 요청한다.
 *
 * <p>@Transactional을 걸지 않는다. 실제 요청처럼 서비스 트랜잭션이 TenantContext가 채워진 뒤 새로 시작되는 경로를 확인한다.
 * (테스트 트랜잭션에 참여하는 경로는 DatasetControllerTest가 탄다.) 끝나면 직접 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class TenantIsolationIntegrationTest {

    private static final String PASSWORD = "password1234";
    private static final String CODE_A = "iso-a";
    private static final String CODE_B = "iso-b";
    private static final String EMAIL = "owner@same.io"; // 두 테넌트가 같은 이메일을 쓴다
    private static final String CSV = "id,name\n1,a\n2,b\n";

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    JwtEncoder jwtEncoder;

    @Autowired
    Clock clock;

    private String ownerA;
    private String viewerA;
    private String ownerB;
    private Long datasetB;

    @BeforeEach
    void setUp() throws Exception {
        signup(CODE_A, EMAIL);
        signup(CODE_B, EMAIL);
        ownerA = login(CODE_A, EMAIL);
        ownerB = login(CODE_B, EMAIL);
        addMember(ownerA, "viewer@same.io", MemberRole.VIEWER);
        viewerA = login(CODE_A, "viewer@same.io");

        datasetB = createDataset(ownerB, "B의 데이터셋");
        upload(ownerB, datasetB).andExpect(status().isOk());
    }

    @AfterEach
    void tearDown() {
        for (String code : List.of(CODE_A, CODE_B)) {
            Long tenantId = jdbcTemplate.queryForList("SELECT id FROM tenant WHERE code = ?", Long.class, code)
                    .stream().findFirst().orElse(null);
            if (tenantId == null) {
                continue;
            }
            jdbcTemplate.update("DELETE r FROM data_row r JOIN dataset d ON d.id = r.dataset_id WHERE d.tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE c FROM dataset_column c JOIN dataset d ON d.id = c.dataset_id WHERE d.tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM member WHERE tenant_id = ?", tenantId);
            jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", tenantId);
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"upload", "publish", "deprecate"})
    @DisplayName("A 테넌트 OWNER가 B의 데이터셋을 업로드·공개·폐기하면 404이고, 없는 ID와 응답이 같다")
    void otherTenantIsNotFound(String action) throws Exception {
        MvcResult otherTenant = perform(action, ownerA, datasetB).andExpect(status().isNotFound()).andReturn();
        MvcResult missing = perform(action, ownerA, 999_999_999L).andExpect(status().isNotFound()).andReturn();

        assertThat(otherTenant.getResponse().getContentAsString())
                .isEqualTo(missing.getResponse().getContentAsString())
                .contains("NOT_FOUND");
    }

    @Test
    @DisplayName("거부된 요청 뒤에도 B의 데이터셋은 그대로다 (상태·버전·행·컬럼)")
    void otherTenantDataUnchanged() throws Exception {
        Map<String, Object> before = snapshot(datasetB);

        for (String action : List.of("upload", "publish", "deprecate")) {
            perform(action, ownerA, datasetB).andExpect(status().isNotFound());
        }

        assertThat(snapshot(datasetB)).isEqualTo(before);
    }

    @Test
    @DisplayName("대조군: B는 자기 데이터셋을 공개할 수 있다 (404가 데이터 준비 문제가 아님)")
    void ownerCanAccessOwnDataset() throws Exception {
        perform("publish", ownerB, datasetB)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"));
    }

    @Test
    @DisplayName("A의 VIEWER는 역할 검사에서 먼저 403 (존재 여부와 상관없는 응답)")
    void viewerGetsForbiddenFirst() throws Exception {
        perform("publish", viewerA, datasetB).andExpect(status().isForbidden());
        perform("publish", viewerA, 999_999_999L).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("같은 이메일이 두 테넌트에 있어도 로그인은 각자 자기 테넌트 토큰을 받는다 (로그인은 필터 없이 tenantId 조건으로 찾는다)")
    void loginUnaffected() throws Exception {
        Long tenantA = jdbcTemplate.queryForObject("SELECT id FROM tenant WHERE code = ?", Long.class, CODE_A);
        Long tenantB = jdbcTemplate.queryForObject("SELECT id FROM tenant WHERE code = ?", Long.class, CODE_B);

        assertThat(tenantIdOf(login(CODE_A, EMAIL))).isEqualTo(tenantA);
        assertThat(tenantIdOf(login(CODE_B, EMAIL))).isEqualTo(tenantB);
    }

    @Test
    @DisplayName("B에 있는 이메일도 A에는 회원으로 추가할 수 있다 (중복 검사가 A 안에서만)")
    void memberDuplicateCheckIsPerTenant() throws Exception {
        addMember(ownerB, "shared@same.io", MemberRole.VIEWER);
        addMember(ownerA, "shared@same.io", MemberRole.VIEWER);
    }

    @Test
    @DisplayName("tenantId 클레임이 없는 토큰은 401")
    void tokenWithoutTenantIdRejected() throws Exception {
        var now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder().subject("1").issuedAt(now).expiresAt(now.plusSeconds(60))
                .claim(JwtConfig.ROLE_CLAIM, "OWNER").build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();

        perform("publish", token, datasetB)
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
        assertThat(snapshot(datasetB).get("status")).isEqualTo("DRAFT");
    }

    @Test
    @DisplayName("요청이 끝나면 TenantContext가 비어 있다 (MockMvc는 테스트 스레드에서 실행된다)")
    void contextClearedAfterRequest() throws Exception {
        perform("publish", ownerB, datasetB).andExpect(status().isOk());

        assertThat(TenantContext.current()).isEmpty();
    }

    // ---------- helpers ----------

    private Map<String, Object> snapshot(Long datasetId) {
        return jdbcTemplate.queryForMap("""
                SELECT status, dataset_version, lock_version, row_count,
                       (SELECT COUNT(*) FROM dataset_column WHERE dataset_id = d.id) AS column_count,
                       (SELECT COUNT(*) FROM data_row WHERE dataset_id = d.id) AS data_row_count
                FROM dataset d WHERE id = ?
                """, datasetId);
    }

    private ResultActions perform(String action, String token, Long datasetId) throws Exception {
        if (action.equals("upload")) {
            return upload(token, datasetId);
        }
        return mockMvc.perform(post("/api/datasets/{id}/" + action, datasetId).header("Authorization", "Bearer " + token));
    }

    private ResultActions upload(String token, Long datasetId) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "data.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8));
        return mockMvc.perform(multipart("/api/datasets/{id}/upload", datasetId).file(file)
                .header("Authorization", "Bearer " + token));
    }

    private Long createDataset(String token, String name) throws Exception {
        String response = mockMvc.perform(post("/api/datasets").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.datasetId")).longValue();
    }

    private void signup(String tenantCode, String email) throws Exception {
        String body = """
                {"tenantName":"격리 테스트","tenantCode":"%s","email":"%s","password":"%s"}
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

    private void addMember(String token, String email, MemberRole role) throws Exception {
        String body = """
                {"email":"%s","password":"%s","role":"%s"}
                """.formatted(email, PASSWORD, role.name());
        mockMvc.perform(post("/api/members").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
    }

    private Long tenantIdOf(String token) throws Exception {
        String response = mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.tenantId")).longValue();
    }
}
