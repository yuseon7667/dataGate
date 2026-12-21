package com.datagate.openapi.support;

import com.jayway.jsonpath.JsonPath;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Open API 통합 테스트 준비: 가입·로그인, 데이터셋 생성·업로드·공개, 활용 신청·승인, 키 발급을 실제 API로 한다.
 * 테스트는 @Transactional 없이 커밋하므로 {@link #cleanUp}으로 직접 지운다.
 */
public class OpenApiFixture {

    private static final String PASSWORD = "password1234";

    private final MockMvc mockMvc;
    private final JdbcTemplate jdbcTemplate;

    public OpenApiFixture(MockMvc mockMvc, JdbcTemplate jdbcTemplate) {
        this.mockMvc = mockMvc;
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 테넌트를 만들고 OWNER 토큰을 돌려준다. */
    public String ownerToken(String tenantCode) throws Exception {
        String email = "owner@" + tenantCode + ".io";
        String tenantName = tenantCode.substring(tenantCode.length() - 1).toUpperCase();
        mockMvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON).content("""
                        {"tenantName":"%s","tenantCode":"%s","email":"%s","password":"%s"}
                        """.formatted(tenantName, tenantCode, email, PASSWORD)))
                .andExpect(status().isCreated());
        String response = body(mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("""
                        {"tenantCode":"%s","email":"%s","password":"%s"}
                        """.formatted(tenantCode, email, PASSWORD)))
                .andExpect(status().isOk()));
        return JsonPath.read(response, "$.accessToken");
    }

    public Long publishedDataset(String ownerToken, String name, String csv) throws Exception {
        Long id = createDataset(ownerToken, name);
        upload(ownerToken, id, csv);
        mockMvc.perform(post("/api/datasets/{id}/publish", id).header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk());
        return id;
    }

    public Long createDataset(String ownerToken, String name) throws Exception {
        String response = body(mockMvc.perform(post("/api/datasets").header("Authorization", "Bearer " + ownerToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"" + name + "\"}"))
                .andExpect(status().isCreated()));
        return ((Number) JsonPath.read(response, "$.datasetId")).longValue();
    }

    public void upload(String ownerToken, Long datasetId, String csv) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "data.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/datasets/{id}/upload", datasetId).file(file).header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk());
    }

    public void deprecate(String ownerToken, Long datasetId) throws Exception {
        mockMvc.perform(post("/api/datasets/{id}/deprecate", datasetId).header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk());
    }

    /** 신청자가 신청하고 소유 테넌트가 승인한 뒤 신청자가 발급받은 키 원문. */
    public String issuedKey(String applicantToken, String ownerToken, Long datasetId) throws Exception {
        String applied = body(mockMvc.perform(post("/api/catalog/datasets/{id}/applications", datasetId)
                        .header("Authorization", "Bearer " + applicantToken).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isCreated()));
        Long applicationId = ((Number) JsonPath.read(applied, "$.applicationId")).longValue();
        mockMvc.perform(post("/api/applications/{id}/approve", applicationId).header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isOk());
        String issued = body(mockMvc.perform(post("/api/applications/{id}/api-key", applicationId)
                        .header("Authorization", "Bearer " + applicantToken))
                .andExpect(status().isCreated()));
        return JsonPath.read(issued, "$.apiKey");
    }

    /** 컬럼 순서대로 std_name. CSV 헤더가 어떤 표준명으로 바뀌었는지 테스트가 추측하지 않게 DB에서 읽는다. */
    public List<String> stdNames(Long datasetId) {
        return jdbcTemplate.queryForList(
                "SELECT std_name FROM dataset_column WHERE dataset_id = ? ORDER BY ordinal_position", String.class, datasetId);
    }

    public void cleanUp(String... tenantCodes) {
        List<Long> tenantIds = List.of(tenantCodes).stream()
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

    public static String body(ResultActions actions) throws Exception {
        return actions.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
