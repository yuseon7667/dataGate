package com.datagate.apiapplication.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.apikey.domain.ApiKeyGenerator;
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
import java.time.LocalDateTime;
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
            jdbcTemplate.update("DELETE FROM api_key WHERE owner_tenant_id = ? OR applicant_tenant_id = ?", id, id);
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
    @DisplayName("재신청: 승인(APPROVED)됐고 키를 아직 안 받았으면 409 (발급받으러 가면 된다)")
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

    // ---------- API 키 발급 (FR-07, 결정: 신청자가 직접 발급) ----------

    @Test
    @DisplayName("신청자가 발급: 201, 원문 형식·prefix·만료(30일 뒤). DB에는 sha256(원문)과 prefix만 있고 원문은 없다")
    void applicantIssuesKey() throws Exception {
        Long id = approvedApplication(viewerC);

        MvcResult result = issueKey(viewerC, id)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.applicationId").value(id))
                .andReturn();
        String body = result.getResponse().getContentAsString();
        String raw = JsonPath.read(body, "$.apiKey");
        String prefix = JsonPath.read(body, "$.prefix");

        assertThat(raw).matches("dg_[a-z0-9]{8}_[A-Za-z0-9_-]{43}").startsWith(prefix + "_");
        Map<String, Object> key = keyRow(id);
        assertThat(key.get("key_hash")).isEqualTo(ApiKeyGenerator.hash(raw));
        assertThat(key.get("prefix")).isEqualTo(prefix);
        assertThat(key.get("status")).isEqualTo("ACTIVE");
        assertThat(key.values()).noneMatch(v -> raw.equals(String.valueOf(v)));
        LocalDateTime createdAt = (LocalDateTime) key.get("created_at");
        assertThat((LocalDateTime) key.get("expires_at")).isEqualTo(createdAt.plusDays(30));
        assertThat(rawKeyStoredAnywhere(raw)).isFalse();
    }

    @Test
    @DisplayName("두 번째 발급은 409 API_KEY_ALREADY_ISSUED (원문은 다시 볼 수 없다), 키는 1개 그대로")
    void secondIssueConflicts() throws Exception {
        Long id = approvedApplication(viewerC);
        String firstHash = ApiKeyGenerator.hash(JsonPath.read(
                issueKey(viewerC, id).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.apiKey"));

        issueKey(viewerC, id)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("API_KEY_ALREADY_ISSUED"))
                .andExpect(jsonPath("$.apiKey").doesNotExist());
        assertThat(keyRow(id).get("key_hash")).isEqualTo(firstHash);
    }

    @Test
    @DisplayName("승인 전(REQUESTED)·반려된 신청은 409 INVALID_STATE, 키 없음")
    void notApprovedCannotIssue() throws Exception {
        Long requested = applicationId(apply(viewerC, published, null));
        issueKey(viewerC, requested).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));

        reject(ownerP, requested, "사유").andExpect(status().isOk());
        issueKey(viewerC, requested).andExpect(status().isConflict());
        assertThat(keyCount(requested)).isZero();
    }

    @Test
    @DisplayName("신청자 본인만 발급: 같은 테넌트 다른 회원 403, 소유 테넌트(승인자) 403, 제3 테넌트는 없는 ID와 같은 404")
    void onlyApplicantCanIssue() throws Exception {
        Long id = approvedApplication(viewerC);

        issueKey(ownerC, id).andExpect(status().isForbidden());
        issueKey(ownerP, id).andExpect(status().isForbidden());
        String missing = issueKey(ownerT, MISSING_ID).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(issueKey(ownerT, id).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString())
                .isEqualTo(missing);
        assertThat(keyCount(id)).isZero();

        issueKey(viewerC, id).andExpect(status().isCreated()); // 대조군
    }

    @Test
    @DisplayName("승인 뒤 데이터셋이 폐기되면 발급은 409, 키 없음")
    void cannotIssueAfterDatasetDeprecated() throws Exception {
        Long id = approvedApplication(viewerC);
        mockMvc.perform(post("/api/datasets/{id}/deprecate", published).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isOk());

        issueKey(viewerC, id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(keyCount(id)).isZero();
    }

    @Test
    @DisplayName("목록에는 키 요약(prefix·상태·만료)만 나오고 원문은 어디에도 없다. 발급 전이면 apiKey는 null")
    void listsShowKeySummaryWithoutRaw() throws Exception {
        Long id = approvedApplication(viewerC);
        listMine(viewerC).andExpect(jsonPath("$.content[0].apiKey").doesNotExist());

        String raw = JsonPath.read(
                issueKey(viewerC, id).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.apiKey");
        String prefix = raw.substring(0, 11);

        for (ResultActions list : List.of(listMine(viewerC), listReceived(ownerP))) {
            String body = list
                    .andExpect(jsonPath("$.content[0].apiKey.prefix").value(prefix))
                    .andExpect(jsonPath("$.content[0].apiKey.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.content[0].apiKey.expiresAt").exists())
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).doesNotContain(raw).doesNotContain(ApiKeyGenerator.hash(raw));
        }
    }

    @Test
    @DisplayName("재신청: 키가 사용 가능하면 409")
    void reapplyWhileKeyUsable() throws Exception {
        Long id = approvedApplication(viewerC);
        issueKey(viewerC, id).andExpect(status().isCreated());

        apply(viewerC, published, null).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("APPLICATION_IN_PROGRESS"));
    }

    @Test
    @DisplayName("재신청: 키가 만료(expires_at 지남, 상태는 아직 ACTIVE)되면 201 새 신청. 기존 신청·키는 그대로")
    void reapplyAfterKeyExpired() throws Exception {
        Long first = approvedApplication(viewerC);
        issueKey(viewerC, first).andExpect(status().isCreated());
        jdbcTemplate.update("UPDATE api_key SET expires_at = ? WHERE application_id = ?",
                LocalDateTime.now().minusSeconds(1), first);

        Long second = applicationId(apply(viewerC, published, null).andExpect(status().isCreated()));

        assertThat(second).isNotEqualTo(first);
        assertThat(row(first)).containsEntry("status", "APPROVED");
        assertThat(keyRow(first).get("status")).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("재신청: 키가 폐기(REVOKED)·EXPIRED 상태면 만료 전이어도 201 (폐기 API는 FR-07 PR B, 여기선 상태만 바꿔 확인)")
    void reapplyAfterKeyRevokedOrExpiredStatus() throws Exception {
        for (String status : List.of("REVOKED", "EXPIRED")) {
            Long id = approvedApplication(viewerC);
            issueKey(viewerC, id).andExpect(status().isCreated());
            jdbcTemplate.update("UPDATE api_key SET status = ? WHERE application_id = ?", status, id);
        }
        apply(viewerC, published, null).andExpect(status().isCreated());
    }

    // ---------- API 키 폐기 (FR-07 PR B) ----------

    @Test
    @DisplayName("소유 테넌트 OWNER가 폐기: 200, 키 상태 REVOKED·폐기 시각 기록, 목록에도 REVOKED")
    void ownerRevokesKey() throws Exception {
        Long id = approvedApplication(viewerC);
        issueKey(viewerC, id).andExpect(status().isCreated());

        revokeKey(ownerP, id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.applicationId").value(id))
                .andExpect(jsonPath("$.apiKey.status").value("REVOKED"));

        Map<String, Object> key = keyRow(id);
        assertThat(key.get("status")).isEqualTo("REVOKED");
        assertThat(key.get("revoked_at")).isNotNull();
        listMine(viewerC).andExpect(jsonPath("$.content[0].apiKey.status").value("REVOKED"));
    }

    @Test
    @DisplayName("소유 테넌트 ADMIN도 폐기할 수 있다")
    void adminRevokesKey() throws Exception {
        Long id = approvedApplication(viewerC);
        issueKey(viewerC, id).andExpect(status().isCreated());

        revokeKey(adminP, id).andExpect(status().isOk());
    }

    @Test
    @DisplayName("폐기 권한: 소유 테넌트 VIEWER 403, 신청 테넌트 OWNER(신청자 쪽) 403, 제3 테넌트는 없는 ID와 같은 404. 키는 ACTIVE 그대로")
    void revokePermissions() throws Exception {
        Long id = approvedApplication(viewerC);
        issueKey(viewerC, id).andExpect(status().isCreated());

        revokeKey(viewerP, id).andExpect(status().isForbidden());
        revokeKey(ownerC, id).andExpect(status().isForbidden());
        revokeKey(viewerC, id).andExpect(status().isForbidden()); // 신청자 본인도 폐기 불가 (VIEWER라 역할 검사에서 먼저)
        String missing = revokeKey(ownerT, MISSING_ID).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString();
        assertThat(revokeKey(ownerT, id).andExpect(status().isNotFound()).andReturn().getResponse().getContentAsString())
                .isEqualTo(missing);
        assertThat(keyRow(id).get("status")).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("키를 아직 발급받지 않은 신청을 폐기하면 404")
    void revokeWithoutKey() throws Exception {
        Long id = approvedApplication(viewerC);

        revokeKey(ownerP, id).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    @DisplayName("이미 폐기된 키를 다시 폐기하면 409 INVALID_STATE, 처음 폐기 시각 그대로")
    void revokeTwice() throws Exception {
        Long id = approvedApplication(viewerC);
        issueKey(viewerC, id).andExpect(status().isCreated());
        revokeKey(ownerP, id).andExpect(status().isOk());
        Object firstRevokedAt = keyRow(id).get("revoked_at");

        revokeKey(adminP, id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertThat(keyRow(id).get("revoked_at")).isEqualTo(firstRevokedAt);
    }

    @Test
    @DisplayName("재신청: 폐기 API로 키를 폐기하면 신청자는 바로 201 새 신청 (결정 ③)")
    void reapplyAfterRevokeApi() throws Exception {
        Long first = approvedApplication(viewerC);
        issueKey(viewerC, first).andExpect(status().isCreated());
        apply(viewerC, published, null).andExpect(status().isConflict());

        revokeKey(ownerP, first).andExpect(status().isOk());

        apply(viewerC, published, null).andExpect(status().isCreated());
    }

    // ---------- helpers ----------

    private ResultActions revokeKey(String token, Long applicationId) throws Exception {
        return mockMvc.perform(post("/api/applications/{id}/api-key/revoke", applicationId).header("Authorization", "Bearer " + token));
    }

    /** 신청하고 소유 테넌트 OWNER가 승인한 신청 ID. 같은 신청자의 이전 신청이 진행 중이면 신청에서 409로 실패한다. */
    private Long approvedApplication(String applicantToken) throws Exception {
        Long id = applicationId(apply(applicantToken, published, null));
        approve(ownerP, id).andExpect(status().isOk());
        return id;
    }

    private ResultActions issueKey(String token, Long applicationId) throws Exception {
        return mockMvc.perform(post("/api/applications/{id}/api-key", applicationId).header("Authorization", "Bearer " + token));
    }

    private Map<String, Object> keyRow(Long applicationId) {
        return jdbcTemplate.queryForMap("SELECT * FROM api_key WHERE application_id = ?", applicationId);
    }

    private long keyCount(Long applicationId) {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM api_key WHERE application_id = ?", Long.class, applicationId);
        return count == null ? 0 : count;
    }

    /** api_key의 모든 문자열 컬럼에 원문이 있는지. */
    private boolean rawKeyStoredAnywhere(String raw) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM api_key WHERE key_hash = ? OR prefix = ?", Long.class, raw, raw);
        return count != null && count > 0;
    }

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
