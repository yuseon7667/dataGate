package com.datagate.apiapplication.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.member.domain.MemberRole;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 활용 신청·승인·반려 (FR-06): 역할별 권한, 테넌트 격리, 재신청 규칙, 공개 카탈로그.
 * 가입·로그인 API로 실제 토큰을 받아 요청한다.
 *
 * <p>테넌트: P(데이터 제공, 소유 테넌트), C(데이터 사용, 신청 테넌트), T(제3 테넌트).
 * <p>@Transactional을 걸지 않는다. 실제 요청처럼 서비스 트랜잭션이 TenantContext가 채워진 뒤 시작되는 경로를 탄다. 끝나면 직접 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ApiApplicationIntegrationTest {

    private static final String PASSWORD = "password1234";
    private static final String CODE_P = "app-p";
    private static final String CODE_C = "app-c";
    private static final String CODE_T = "app-t";
    private static final String CSV = "id,name\n1,a\n2,b\n";
    private static final long MISSING_ID = 999_999_999L;

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private String ownerP;
    private String adminP;
    private String viewerP;
    private String ownerC;
    private String viewerC;
    private String ownerT;
    private Long published;

    @BeforeEach
    void setUp() throws Exception {
        signup(CODE_P, "owner@p.io");
        signup(CODE_C, "owner@c.io");
        signup(CODE_T, "owner@t.io");
        ownerP = login(CODE_P, "owner@p.io");
        ownerC = login(CODE_C, "owner@c.io");
        ownerT = login(CODE_T, "owner@t.io");
        addMember(ownerP, "admin@p.io", MemberRole.ADMIN);
        addMember(ownerP, "viewer@p.io", MemberRole.VIEWER);
        addMember(ownerC, "viewer@c.io", MemberRole.VIEWER);
        adminP = login(CODE_P, "admin@p.io");
        viewerP = login(CODE_P, "viewer@p.io");
        viewerC = login(CODE_C, "viewer@c.io");
        published = publishedDataset(ownerP, "P 공개");
    }

    @AfterEach
    void tearDown() {
        List<Long> tenantIds = List.of(CODE_P, CODE_C, CODE_T).stream()
                .flatMap(code -> jdbcTemplate.queryForList("SELECT id FROM tenant WHERE code = ?", Long.class, code).stream())
                .toList();
        for (Long id : tenantIds) {
            jdbcTemplate.update("DELETE FROM api_application WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", id, id);
        }
        for (Long id : tenantIds) {
            jdbcTemplate.update("DELETE r FROM data_row r JOIN dataset d ON d.id = r.dataset_id WHERE d.tenant_id = ?", id);
            jdbcTemplate.update("DELETE c FROM dataset_column c JOIN dataset d ON d.id = c.dataset_id WHERE d.tenant_id = ?", id);
            jdbcTemplate.update("DELETE FROM dataset WHERE tenant_id = ?", id);
            jdbcTemplate.update("DELETE FROM member WHERE tenant_id = ?", id);
            jdbcTemplate.update("DELETE FROM tenant WHERE id = ?", id);
        }
    }

    // ---------- 신청 ----------

    @Test
    @DisplayName("다른 테넌트 VIEWER도 신청할 수 있다: 201, REQUESTED, 소유·신청 테넌트가 기록된다")
    void viewerCanApply() throws Exception {
        apply(viewerC, published, "분석용")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.datasetId").value(published))
                .andExpect(jsonPath("$.ownerTenantId").value(tenantId(CODE_P)))
                .andExpect(jsonPath("$.applicantTenantId").value(tenantId(CODE_C)))
                .andExpect(jsonPath("$.reason").value("분석용"));
    }

    @Test
    @DisplayName("신청 본문 없이도 신청할 수 있다 (사유는 선택)")
    void applyWithoutBody() throws Exception {
        mockMvc.perform(post("/api/catalog/datasets/{id}/applications", published).header("Authorization", "Bearer " + ownerC))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reason").doesNotExist());
    }

    @Test
    @DisplayName("자기 테넌트 데이터셋에는 신청할 수 없다: 400, 저장 안 됨")
    void cannotApplyToOwnTenant() throws Exception {
        apply(viewerP, published, null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        assertThat(applicationCount()).isZero();
    }

    @Test
    @DisplayName("DRAFT·DEPRECATED·없는 데이터셋 신청은 모두 같은 404 (DRAFT·DEPRECATED 존재를 숨긴다)")
    void nonPublishedIsNotFound() throws Exception {
        Long draft = createDataset(ownerP, "P 초안");
        Long deprecated = publishedDataset(ownerP, "P 폐기");
        mockMvc.perform(post("/api/datasets/{id}/deprecate", deprecated).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isOk());

        String missingBody = apply(ownerC, MISSING_ID, null).andExpect(status().isNotFound()).andReturn()
                .getResponse().getContentAsString();
        for (Long id : List.of(draft, deprecated)) {
            assertThat(apply(ownerC, id, null).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString())
                    .isEqualTo(missingBody)
                    .contains("NOT_FOUND");
        }
        assertThat(applicationCount()).isZero();
    }

    @Test
    @DisplayName("신청 사유가 1000자를 넘으면 400, 저장 안 됨. 1000자는 허용")
    void applyReasonLength() throws Exception {
        apply(viewerC, published, "가".repeat(1001))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        assertThat(applicationCount()).isZero();

        apply(viewerC, published, "가".repeat(1000)).andExpect(status().isCreated());
    }

    // ---------- 재신청 규칙 (결정 ③, B) ----------

    @Test
    @DisplayName("재신청: 심사 대기(REQUESTED)가 있으면 409, 레코드는 1건 그대로")
    void reapplyWhileRequested() throws Exception {
        apply(viewerC, published, null).andExpect(status().isCreated());

        apply(viewerC, published, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("APPLICATION_IN_PROGRESS"));
        assertThat(applicationCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("재신청: 반려(REJECTED)됐으면 201 새 신청, 반려된 레코드는 사유와 함께 남는다")
    void reapplyAfterRejected() throws Exception {
        Long first = applicationId(apply(viewerC, published, null));
        reject(ownerP, first, "용도 불명확").andExpect(status().isOk());

        Long second = applicationId(apply(viewerC, published, "용도 보완").andExpect(status().isCreated()));

        assertThat(second).isNotEqualTo(first);
        assertThat(row(first)).containsEntry("status", "REJECTED").containsEntry("reject_reason", "용도 불명확");
        assertThat(row(second)).containsEntry("status", "REQUESTED");
    }

    @Test
    @DisplayName("재신청: 승인(APPROVED)됐으면 409 (키 만료·폐기 뒤 재신청은 FR-07)")
    void reapplyAfterApproved() throws Exception {
        Long first = applicationId(apply(viewerC, published, null));
        approve(ownerP, first).andExpect(status().isOk());

        apply(viewerC, published, null).andExpect(status().isConflict());
        assertThat(applicationCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("재신청 판단은 신청자 단위: 같은 테넌트의 다른 회원은 따로 신청할 수 있다")
    void otherMemberOfSameTenantCanApply() throws Exception {
        apply(viewerC, published, null).andExpect(status().isCreated());
        apply(ownerC, published, null).andExpect(status().isCreated());
    }

    // ---------- 승인·반려 권한 ----------

    @Test
    @DisplayName("소유 테넌트 OWNER가 승인: 200 APPROVED, 검토자·시각 기록")
    void ownerApproves() throws Exception {
        Long id = applicationId(apply(viewerC, published, null));

        approve(ownerP, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.reviewedBy").value(memberId(CODE_P, "owner@p.io")))
                .andExpect(jsonPath("$.reviewedAt").exists());
    }

    @Test
    @DisplayName("소유 테넌트 ADMIN이 반려: 200 REJECTED, 사유 저장")
    void adminRejects() throws Exception {
        Long id = applicationId(apply(viewerC, published, null));

        reject(adminP, id, "  용도 불명확 ")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.rejectReason").value("용도 불명확"));
    }

    @Test
    @DisplayName("소유 테넌트 VIEWER는 승인·반려·받은 목록 403 (역할 검사)")
    void viewerCannotReview() throws Exception {
        Long id = applicationId(apply(viewerC, published, null));

        approve(viewerP, id).andExpect(status().isForbidden());
        reject(viewerP, id, "사유").andExpect(status().isForbidden());
        mockMvc.perform(get("/api/applications/received").header("Authorization", "Bearer " + viewerP))
                .andExpect(status().isForbidden());
        assertThat(row(id)).containsEntry("status", "REQUESTED");
    }

    @Test
    @DisplayName("신청 테넌트 OWNER가 자기 신청을 승인·반려하면 403, 상태 그대로 (자기 승인 차단)")
    void applicantTenantCannotReview() throws Exception {
        Long id = applicationId(apply(viewerC, published, null));

        approve(ownerC, id).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        reject(ownerC, id, "사유").andExpect(status().isForbidden());
        assertThat(row(id)).containsEntry("status", "REQUESTED").containsEntry("lock_version", 0L);
    }

    @Test
    @DisplayName("제3 테넌트 OWNER가 승인·반려하면 없는 ID와 같은 404, 상태 그대로")
    void thirdTenantIsNotFound() throws Exception {
        Long id = applicationId(apply(viewerC, published, null));

        String missing = approve(ownerT, MISSING_ID).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(approve(ownerT, id).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString())
                .isEqualTo(missing);
        reject(ownerT, id, "사유").andExpect(status().isNotFound());
        assertThat(row(id)).containsEntry("status", "REQUESTED").containsEntry("lock_version", 0L);
    }

    @Test
    @DisplayName("반려 사유가 없거나 공백이거나 500자를 넘으면 400, 상태 그대로. 500자는 허용")
    void rejectReasonValidation() throws Exception {
        Long id = applicationId(apply(viewerC, published, null));

        mockMvc.perform(post("/api/applications/{id}/reject", id).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isBadRequest());
        reject(ownerP, id, "   ").andExpect(status().isBadRequest());
        reject(ownerP, id, "가".repeat(501)).andExpect(status().isBadRequest());
        assertThat(row(id)).containsEntry("status", "REQUESTED");

        reject(ownerP, id, "가".repeat(500)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("이미 처리된 신청을 다시 승인·반려하면 409 INVALID_STATE")
    void alreadyReviewed() throws Exception {
        Long id = applicationId(apply(viewerC, published, null));
        approve(ownerP, id).andExpect(status().isOk());

        approve(adminP, id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        reject(adminP, id, "사유").andExpect(status().isConflict());
        assertThat(row(id)).containsEntry("status", "APPROVED");
    }

    @Test
    @DisplayName("신청 뒤 데이터셋이 폐기되면 승인은 409 INVALID_STATE이고 상태 그대로, 반려는 된다")
    void cannotApproveAfterDatasetDeprecated() throws Exception {
        Long toApprove = applicationId(apply(viewerC, published, null));
        Long toReject = applicationId(apply(ownerC, published, null));
        mockMvc.perform(post("/api/datasets/{id}/deprecate", published).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isOk());

        approve(ownerP, toApprove)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(row(toApprove)).containsEntry("status", "REQUESTED").containsEntry("lock_version", 0L);

        reject(ownerP, toReject, "데이터셋 폐기").andExpect(status().isOk());
    }

    @Test
    @DisplayName("데이터셋 상태 확인은 권한 확인 뒤: 폐기된 데이터셋이어도 제3 테넌트는 404, 신청 테넌트는 403")
    void datasetCheckDoesNotLeakBeforeAuthorization() throws Exception {
        Long id = applicationId(apply(viewerC, published, null));
        mockMvc.perform(post("/api/datasets/{id}/deprecate", published).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isOk());

        approve(ownerT, id).andExpect(status().isNotFound());
        approve(ownerC, id).andExpect(status().isForbidden());
    }

    // ---------- 목록 ----------

    @Test
    @DisplayName("받은 목록은 소유 테넌트에만, 내 목록은 신청자 본인에게만 보인다. 제3 테넌트에는 어디에도 없다")
    void listsAreIsolated() throws Exception {
        Long id = applicationId(apply(viewerC, published, null));
        int idInt = id.intValue();

        listReceived(ownerP).andExpect(jsonPath("$.content[*].applicationId", hasItem(idInt)));
        listMine(viewerC).andExpect(jsonPath("$.content[*].applicationId", hasItem(idInt)));

        listReceived(ownerC).andExpect(jsonPath("$.content[*].applicationId", not(hasItem(idInt))));
        listMine(ownerC).andExpect(jsonPath("$.content[*].applicationId", not(hasItem(idInt))));
        listReceived(ownerT).andExpect(jsonPath("$.totalElements").value(0));
        listMine(ownerT).andExpect(jsonPath("$.totalElements").value(0));
    }

    @Test
    @DisplayName("목록 size가 1~100 밖이면 400")
    void listSizeBoundary() throws Exception {
        for (String size : List.of("0", "101")) {
            mockMvc.perform(get("/api/applications/mine").param("size", size).header("Authorization", "Bearer " + viewerC))
                    .andExpect(status().isBadRequest());
            mockMvc.perform(get("/api/catalog/datasets").param("size", size).header("Authorization", "Bearer " + viewerC))
                    .andExpect(status().isBadRequest());
        }
        mockMvc.perform(get("/api/catalog/datasets").param("size", "100").header("Authorization", "Bearer " + viewerC))
                .andExpect(status().isOk());
    }

    // ---------- 공개 카탈로그 (결정 ①) ----------

    @Test
    @DisplayName("카탈로그: 다른 테넌트의 PUBLISHED만 보인다. DRAFT·DEPRECATED·자기 테넌트 데이터셋은 안 보인다")
    void catalogShowsOnlyOthersPublished() throws Exception {
        Long draft = createDataset(ownerP, "P 초안");
        Long deprecated = publishedDataset(ownerP, "P 폐기");
        mockMvc.perform(post("/api/datasets/{id}/deprecate", deprecated).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isOk());
        Long publishedC = publishedDataset(ownerC, "C 공개");

        mockMvc.perform(get("/api/catalog/datasets").header("Authorization", "Bearer " + viewerC))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].datasetId", hasItem(published.intValue())))
                .andExpect(jsonPath("$.content[*].datasetId", not(hasItem(draft.intValue()))))
                .andExpect(jsonPath("$.content[*].datasetId", not(hasItem(deprecated.intValue()))))
                .andExpect(jsonPath("$.content[*].datasetId", not(hasItem(publishedC.intValue()))))
                .andExpect(jsonPath("$.content[?(@.datasetId == " + published + ")].ownerTenantName").value(hasItem("P")));

        // 카탈로그가 보여 준다고 Dataset 필터가 풀린 것은 아니다: 내부 단건 조회는 여전히 404
        mockMvc.perform(get("/api/datasets/{id}", published).header("Authorization", "Bearer " + viewerC))
                .andExpect(status().isNotFound());
    }

    // ---------- helpers ----------

    private ResultActions apply(String token, Long datasetId, String reason) throws Exception {
        String body = reason == null ? "{}" : "{\"reason\":\"" + reason + "\"}";
        return mockMvc.perform(post("/api/catalog/datasets/{id}/applications", datasetId)
                .header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions approve(String token, Long id) throws Exception {
        return mockMvc.perform(post("/api/applications/{id}/approve", id).header("Authorization", "Bearer " + token));
    }

    private ResultActions reject(String token, Long id, String reason) throws Exception {
        return mockMvc.perform(post("/api/applications/{id}/reject", id).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"" + reason + "\"}"));
    }

    private ResultActions listMine(String token) throws Exception {
        return mockMvc.perform(get("/api/applications/mine").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    private ResultActions listReceived(String token) throws Exception {
        return mockMvc.perform(get("/api/applications/received").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
    }

    private Long applicationId(ResultActions actions) throws Exception {
        MvcResult result = actions.andExpect(status().isCreated()).andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.applicationId")).longValue();
    }

    private Map<String, Object> row(Long id) {
        return jdbcTemplate.queryForMap("SELECT status, reject_reason, lock_version FROM api_application WHERE id = ?", id);
    }

    private long applicationCount() {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM api_application WHERE owner_tenant_id = ?", Long.class, tenantId(CODE_P));
        return count == null ? 0 : count;
    }

    private Long tenantId(String code) {
        return jdbcTemplate.queryForObject("SELECT id FROM tenant WHERE code = ?", Long.class, code);
    }

    private Long memberId(String code, String email) {
        return jdbcTemplate.queryForObject(
                "SELECT m.id FROM member m JOIN tenant t ON t.id = m.tenant_id WHERE t.code = ? AND m.email = ?",
                Long.class, code, email);
    }

    private Long publishedDataset(String token, String name) throws Exception {
        Long id = createDataset(token, name);
        MockMultipartFile file = new MockMultipartFile("file", "data.csv", "text/csv", CSV.getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/datasets/{id}/upload", id).file(file).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/datasets/{id}/publish", id).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        return id;
    }

    private Long createDataset(String token, String name) throws Exception {
        String response = mockMvc.perform(post("/api/datasets").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return ((Number) JsonPath.read(response, "$.datasetId")).longValue();
    }

    private void signup(String tenantCode, String email) throws Exception {
        String tenantName = tenantCode.substring(tenantCode.length() - 1).toUpperCase();
        String body = """
                {"tenantName":"%s","tenantCode":"%s","email":"%s","password":"%s"}
                """.formatted(tenantName, tenantCode, email, PASSWORD);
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
}
