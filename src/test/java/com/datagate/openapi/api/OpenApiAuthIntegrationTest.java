package com.datagate.openapi.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.apikey.domain.ApiKeyGenerator;
import com.datagate.common.tenant.TenantContext;
import com.datagate.openapi.infra.OpenApiKeyLookup;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Open API 키 인증 (FR-08 PR A): {@code X-API-Key} 401 경로, 키의 데이터셋·PUBLISHED 확인(404), 인증 방식 분리.
 * 가입·신청·승인·발급 API를 실제로 거쳐 받은 키 원문으로 요청한다.
 *
 * <p>테넌트: P(데이터 제공, 소유), C(데이터 사용, 키 보유). C의 키는 P의 데이터셋 {@code dataset} 하나만 가리킨다.
 * <p>@Transactional을 걸지 않는다. 실제 요청처럼 TenantContext가 빈 채로 서비스 트랜잭션이 시작되는 경로를 탄다. 끝나면 직접 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class OpenApiAuthIntegrationTest {

    private static final String PASSWORD = "password1234";
    private static final String CODE_P = "oapi-p";
    private static final String CODE_C = "oapi-c";
    private static final String CSV = "id,name\n1,a\n2,b\n3,c\n";
    private static final long MISSING_ID = 999_999_999L;

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    OpenApiKeyLookup keyLookup;

    private String ownerP;
    private String ownerC;
    private Long dataset;
    private Long applicationId;
    private String rawKey;

    @BeforeEach
    void setUp() throws Exception {
        signup(CODE_P, "owner@p.io");
        signup(CODE_C, "owner@c.io");
        ownerP = login(CODE_P, "owner@p.io");
        ownerC = login(CODE_C, "owner@c.io");
        dataset = publishedDataset(ownerP, "P 공개");
        applicationId = approvedApplication(ownerC, dataset);
        rawKey = issueKey(ownerC, applicationId);
    }

    @AfterEach
    void tearDown() {
        List<Long> tenantIds = List.of(CODE_P, CODE_C).stream()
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

    // ---------- 성공 ----------

    @Test
    @DisplayName("유효한 키로 키의 데이터셋을 조회하면 200: 메타데이터와 컬럼(표준 컬럼명·타입), 소유 테넌트·원본 헤더는 없음")
    void validKey() throws Exception {
        List<Map<String, Object>> columns = jdbcTemplate.queryForList(
                "SELECT std_name, data_type FROM dataset_column WHERE dataset_id = ? ORDER BY ordinal_position", dataset);

        openApiGet(dataset, rawKey)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetId").value(dataset))
                .andExpect(jsonPath("$.name").value("P 공개"))
                .andExpect(jsonPath("$.datasetVersion").value(1))
                .andExpect(jsonPath("$.rowCount").value(3))
                .andExpect(jsonPath("$.columns", hasSize(2)))
                .andExpect(jsonPath("$.columns[0].ordinalPosition").value(1))
                .andExpect(jsonPath("$.columns[0].stdName").value(columns.get(0).get("std_name")))
                .andExpect(jsonPath("$.columns[0].dataType").value(columns.get(0).get("data_type")))
                .andExpect(jsonPath("$.columns[1].stdName").value(columns.get(1).get("std_name")))
                .andExpect(jsonPath("$.columns[0].sourceName").doesNotExist())
                .andExpect(jsonPath("$.ownerTenantId").doesNotExist());
    }

    @Test
    @DisplayName("만료 1분 전 키는 사용 가능하다 (만료 시각 기준)")
    void keyJustBeforeExpiry() throws Exception {
        setExpiresAt(LocalDateTime.now().plusMinutes(1));

        openApiGet(dataset, rawKey).andExpect(status().isOk());
    }

    // ---------- 401 ----------

    @Test
    @DisplayName("헤더 없음·빈 값·틀린 키·형식만 맞는 키는 모두 401이고 본문이 같다")
    void invalidKeysAreUnauthorized() throws Exception {
        String missingBody = body(mockMvc.perform(get("/open-api/v1/datasets/{id}", dataset)).andExpect(status().isUnauthorized()));
        assertThat(missingBody).contains("AUTHENTICATION_FAILED");

        String wellFormedButUnknown = new ApiKeyGenerator().generate().raw();
        for (String key : List.of(" ", "not-a-key", rawKey + "x", rawKey.toUpperCase(), wellFormedButUnknown)) {
            assertThat(body(openApiGet(dataset, key).andExpect(status().isUnauthorized())))
                    .as("key=%s", key.length() > 10 ? key.substring(0, 10) + "..." : key)
                    .isEqualTo(missingBody);
        }
    }

    @Test
    @DisplayName("만료 시각이 지난 키는 상태가 아직 ACTIVE여도(스케줄러 전) 401, 본문은 틀린 키와 같다")
    void expiredButActiveKey() throws Exception {
        setExpiresAt(LocalDateTime.now().minusSeconds(1));
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM api_key WHERE application_id = ?", String.class, applicationId))
                .isEqualTo("ACTIVE");

        assertThat(body(openApiGet(dataset, rawKey).andExpect(status().isUnauthorized())))
                .isEqualTo(unknownKeyBody());
    }

    @Test
    @DisplayName("스케줄러가 EXPIRED로 바꾼 키는 401")
    void expiredStatusKey() throws Exception {
        setExpiresAt(LocalDateTime.now().minusHours(1));
        jdbcTemplate.update("UPDATE api_key SET status = 'EXPIRED' WHERE application_id = ?", applicationId);

        openApiGet(dataset, rawKey).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("소유 테넌트가 폐기한 키는 바로 401, 본문은 틀린 키와 같다")
    void revokedKey() throws Exception {
        openApiGet(dataset, rawKey).andExpect(status().isOk());
        mockMvc.perform(post("/api/applications/{id}/api-key/revoke", applicationId).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isOk());

        assertThat(body(openApiGet(dataset, rawKey).andExpect(status().isUnauthorized())))
                .isEqualTo(unknownKeyBody());
    }

    // ---------- 인증 방식 분리 ----------

    @Test
    @DisplayName("JWT로 Open API를 부르면 401 (Open API 체인은 JWT를 받지 않는다)")
    void jwtIsNotAcceptedOnOpenApi() throws Exception {
        mockMvc.perform(get("/open-api/v1/datasets/{id}", dataset).header("Authorization", "Bearer " + ownerC))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("AUTHENTICATION_FAILED"));
        // 소유 테넌트 토큰도 마찬가지
        mockMvc.perform(get("/open-api/v1/datasets/{id}", dataset).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("API 키로 내부 API(/api/**)를 부르면 401 (내부 체인은 API 키를 받지 않는다)")
    void apiKeyIsNotAcceptedOnInternalApi() throws Exception {
        mockMvc.perform(get("/api/datasets/{id}", dataset).header(ApiKeyAuthenticationFilter.HEADER, rawKey))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/applications/mine").header(ApiKeyAuthenticationFilter.HEADER, rawKey))
                .andExpect(status().isUnauthorized());
    }

    // ---------- 404: 키의 데이터셋·PUBLISHED ----------

    @Test
    @DisplayName("키의 데이터셋이 아닌 데이터셋은 같은 소유 테넌트의 PUBLISHED여도 404, 없는 ID와 본문이 같다")
    void otherDatasetIsNotFound() throws Exception {
        Long other = publishedDataset(ownerP, "P 다른 공개");
        Long draft = createDataset(ownerP, "P 초안");

        String missingBody = body(openApiGet(MISSING_ID, rawKey).andExpect(status().isNotFound()));
        assertThat(missingBody).contains("NOT_FOUND");
        for (Long id : List.of(other, draft)) {
            assertThat(body(openApiGet(id, rawKey).andExpect(status().isNotFound()))).isEqualTo(missingBody);
        }
    }

    @Test
    @DisplayName("키 발급 뒤 데이터셋이 폐기(DEPRECATED)되면 키가 유효해도 404, 없는 ID와 본문이 같다 (호출마다 확인)")
    void deprecatedDatasetIsNotFound() throws Exception {
        openApiGet(dataset, rawKey).andExpect(status().isOk());
        mockMvc.perform(post("/api/datasets/{id}/deprecate", dataset).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isOk());

        assertThat(body(openApiGet(dataset, rawKey).andExpect(status().isNotFound())))
                .isEqualTo(body(openApiGet(MISSING_ID, rawKey).andExpect(status().isNotFound())));
    }

    // ---------- 필터 우회 경로 보호 ----------

    @Test
    @DisplayName("키 조회는 TenantContext가 있으면 거부한다 (필터가 켜진 채 다른 테넌트 키를 찾지 않게)")
    void keyLookupRejectsTenantContext() {
        String hash = ApiKeyGenerator.hash(rawKey);
        assertThat(keyLookup.findByHash(hash)).isPresent();

        assertThatThrownBy(() -> TenantContext.runAs(tenantId(CODE_C), () -> keyLookup.findByHash(hash)))
                // @Repository의 예외 변환으로 InvalidDataAccessApiUsageException에 감싸져 나온다
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasRootCauseInstanceOf(IllegalStateException.class);
    }

    // ---------- helpers ----------

    private ResultActions openApiGet(Long datasetId, String key) throws Exception {
        MockHttpServletRequestBuilder request = get("/open-api/v1/datasets/{id}", datasetId)
                .header(ApiKeyAuthenticationFilter.HEADER, key);
        return mockMvc.perform(request);
    }

    /** DB(컨테이너) 시각은 UTC라 NOW()를 쓰지 않고 앱과 같은 JVM 시각으로 넣는다. */
    private void setExpiresAt(LocalDateTime expiresAt) {
        jdbcTemplate.update("UPDATE api_key SET expires_at = ? WHERE application_id = ?", expiresAt, applicationId);
    }

    private String unknownKeyBody() throws Exception {
        return body(openApiGet(dataset, new ApiKeyGenerator().generate().raw()).andExpect(status().isUnauthorized()));
    }

    private static String body(ResultActions actions) throws Exception {
        return actions.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private Long approvedApplication(String applicantToken, Long datasetId) throws Exception {
        String response = body(mockMvc.perform(post("/api/catalog/datasets/{id}/applications", datasetId)
                        .header("Authorization", "Bearer " + applicantToken).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isCreated()));
        Long id = ((Number) JsonPath.read(response, "$.applicationId")).longValue();
        mockMvc.perform(post("/api/applications/{id}/approve", id).header("Authorization", "Bearer " + ownerP))
                .andExpect(status().isOk());
        return id;
    }

    private String issueKey(String token, Long applicationId) throws Exception {
        String response = body(mockMvc.perform(post("/api/applications/{id}/api-key", applicationId)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isCreated()));
        return JsonPath.read(response, "$.apiKey");
    }

    private Long tenantId(String code) {
        return jdbcTemplate.queryForObject("SELECT id FROM tenant WHERE code = ?", Long.class, code);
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
        String response = body(mockMvc.perform(post("/api/datasets").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated()));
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
        String response = body(mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()));
        return JsonPath.read(response, "$.accessToken");
    }
}
