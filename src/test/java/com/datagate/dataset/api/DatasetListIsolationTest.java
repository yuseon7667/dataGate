package com.datagate.dataset.api;

import com.datagate.TestcontainersConfiguration;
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
import org.springframework.test.web.servlet.ResultActions;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 데이터셋 목록(NFR-02)과 단건 조회(FR-03)의 테넌트 격리. 두 쿼리 모두 tenantId 조건이 없고 테넌트 필터만 거른다.
 *
 * <p>@Transactional을 걸지 않는다(TenantIsolationIntegrationTest와 같은 이유). 실제 요청처럼 TenantContext가 채워진 뒤
 * 서비스 트랜잭션이 새로 시작되는 경로를 확인한다. 끝나면 직접 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class DatasetListIsolationTest {

    private static final String PASSWORD = "password1234";
    private static final String CODE_A = "list-iso-a";
    private static final String CODE_B = "list-iso-b";
    private static final String EMAIL = "owner@list.io"; // 두 테넌트가 같은 이메일을 쓴다

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private String ownerA;
    private String ownerB;

    @BeforeEach
    void setUp() throws Exception {
        signup(CODE_A, EMAIL);
        signup(CODE_B, EMAIL);
        ownerA = login(CODE_A, EMAIL);
        ownerB = login(CODE_B, EMAIL);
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

    @Test
    @DisplayName("A의 목록에는 A의 데이터셋만 있고, totalElements도 A 것만 센다. B도 마찬가지")
    void eachTenantSeesOnlyOwnDatasets() throws Exception {
        Long a1 = createDataset(ownerA, "A-1");
        Long a2 = createDataset(ownerA, "A-2");
        uploadCsv(ownerA, a2);
        Long b1 = createDataset(ownerB, "B-1");
        uploadCsv(ownerB, b1);
        createDataset(ownerB, "B-2");
        createDataset(ownerB, "B-3");

        String responseA = list(ownerA)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat(ids(responseA)).containsExactly(a2, a1);

        String responseB = list(ownerB)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andReturn().getResponse().getContentAsString();
        assertThat(ids(responseB)).doesNotContain(a1, a2).contains(b1);
    }

    @Test
    @DisplayName("B에만 데이터셋이 있으면 A는 빈 목록을 받는다")
    void emptyWhenOnlyOtherTenantHasData() throws Exception {
        Long b1 = createDataset(ownerB, "B-1");
        uploadCsv(ownerB, b1);

        list(ownerA)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0))
                .andExpect(jsonPath("$.hasNext").value(false));
    }

    @Test
    @DisplayName("단건 조회: A가 B의 데이터셋 ID로 조회하면 404이고, 없는 ID와 응답 본문이 같다. B는 자기 것을 200으로 본다")
    void detailOfOtherTenantIsNotFound() throws Exception {
        Long b1 = createDataset(ownerB, "B-1");
        uploadCsv(ownerB, b1);

        String otherTenant = detail(ownerA, b1).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
        String missing = detail(ownerA, 999_999_999L).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();

        assertThat(otherTenant).isEqualTo(missing).contains("NOT_FOUND").doesNotContain("B-1");
        // 대조군: 404가 데이터 준비 문제가 아님
        detail(ownerB, b1)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("B-1"))
                .andExpect(jsonPath("$.columns.length()").value(2));
    }

    // ---------- helpers ----------

    private ResultActions detail(String token, Long datasetId) throws Exception {
        return mockMvc.perform(get("/api/datasets/{id}", datasetId).header("Authorization", "Bearer " + token));
    }

    private static List<Long> ids(String response) {
        List<Number> ids = JsonPath.read(response, "$.content[*].datasetId");
        return ids.stream().map(Number::longValue).toList();
    }

    private ResultActions list(String token) throws Exception {
        return mockMvc.perform(get("/api/datasets").header("Authorization", "Bearer " + token));
    }

    private void uploadCsv(String token, Long datasetId) throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "data.csv", "text/csv",
                "id,name\n1,a\n2,b\n".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/datasets/{id}/upload", datasetId).file(file)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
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
                {"tenantName":"목록 격리","tenantCode":"%s","email":"%s","password":"%s"}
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
}
