package com.datagate.openapi.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.openapi.application.OpenApiDatasetService;
import com.datagate.openapi.application.OpenApiDatasetService.RowPage;
import com.datagate.openapi.domain.OpenApiPrincipal;
import com.datagate.openapi.domain.RowFilters;
import com.datagate.openapi.support.JdbcStatementCounter;
import com.datagate.openapi.support.OpenApiFixture;
import com.datagate.tenant.domain.TenantPlan;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.datagate.openapi.support.OpenApiFixture.body;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Open API 행 조회 (FR-08 PR B): 필터·커서 페이징, 입력 검증, 재업로드 중 커서, 접근 범위, 쿼리 수.
 *
 * <p>테넌트 P(제공)의 데이터셋 {@code dataset} 6행, C(이용)가 그 키를 가진다. 같은 P의 다른 데이터셋 {@code other}에도 행이 있다.
 * <pre>
 * row station    line memo
 *  1  Gangnam    2    ""
 *  2  gangnam    2    x      ← 대소문자 다름
 *  3  Gangnam    3    ""
 *  4  Seocho     2    y
 *  5  Gangnam    2    z
 *  6  "Gangnam " 2    ""     ← 뒤 공백
 * </pre>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, OpenApiRowsIntegrationTest.CounterConfig.class})
class OpenApiRowsIntegrationTest {

    private static final String CODE_P = "rows-p";
    private static final String CODE_C = "rows-c";
    private static final String CSV = """
            station,line,memo
            Gangnam,2,
            gangnam,2,x
            Gangnam,3,
            Seocho,2,y
            Gangnam,2,z
            "Gangnam ",2,
            """;
    private static final String OTHER_CSV = "station,line,memo\nGangnam,2,other\n";

    @TestConfiguration(proxyBeanMethods = false)
    static class CounterConfig {
        @Bean
        JdbcStatementCounter jdbcStatementCounter() {
            return new JdbcStatementCounter();
        }
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    OpenApiDatasetService datasetService;

    @Autowired
    JdbcStatementCounter statementCounter;

    private OpenApiFixture fixture;
    private String ownerP;
    private Long dataset;
    private Long other;
    private String rawKey;
    private String station;
    private String line;
    private String memo;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenApiFixture(mockMvc, jdbcTemplate);
        ownerP = fixture.ownerToken(CODE_P);
        String ownerC = fixture.ownerToken(CODE_C);
        dataset = fixture.publishedDataset(ownerP, "역 목록", CSV);
        other = fixture.publishedDataset(ownerP, "다른 목록", OTHER_CSV);
        rawKey = fixture.issuedKey(ownerC, ownerP, dataset);
        List<String> stdNames = fixture.stdNames(dataset);
        station = stdNames.get(0);
        line = stdNames.get(1);
        memo = stdNames.get(2);
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp(CODE_P, CODE_C);
    }

    // ---------- 커서 페이징 ----------

    @Test
    @DisplayName("필터 없이 기본 size(100)면 6행 전부, row_no 오름차순, 다음 페이지 없음(nextCursor null)")
    void firstPageWithDefaultSize() throws Exception {
        rows(Map.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetId").value(dataset))
                .andExpect(jsonPath("$.datasetVersion").value(1))
                .andExpect(jsonPath("$.size").value(100))
                .andExpect(jsonPath("$.rows", hasSize(6)))
                .andExpect(jsonPath("$.rows[0].rowNo").value(1))
                .andExpect(jsonPath("$.rows[5].rowNo").value(6))
                .andExpect(jsonPath("$.rows[0].values." + station).value("Gangnam"))
                .andExpect(jsonPath("$.rows[0].values." + memo).value(""))
                .andExpect(jsonPath("$.rows[5].values." + station).value("Gangnam "))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.nextCursor").value(nullValue()));
    }

    @Test
    @DisplayName("size 2로 끝까지: [1,2] [3,4] [5,6]. 남은 행이 size와 딱 같은 마지막 페이지도 hasNext=false")
    void pagesUntilEnd() throws Exception {
        assertThat(allPages(Map.of("size", "2"))).containsExactly(List.of(1, 2), List.of(3, 4), List.of(5, 6));
    }

    @Test
    @DisplayName("values는 컬럼 순서대로 나온다 (MySQL JSON이 바꾼 키 순서를 되돌림)")
    void valuesInColumnOrder() throws Exception {
        String response = body(rows(Map.of("size", "1")).andExpect(status().isOk()));
        String values = response.substring(response.indexOf("\"values\""));
        assertThat(values.indexOf("\"" + station + "\"")).isLessThan(values.indexOf("\"" + line + "\""));
        assertThat(values.indexOf("\"" + line + "\"")).isLessThan(values.indexOf("\"" + memo + "\""));
    }

    // ---------- 필터 ----------

    @Test
    @DisplayName("필터 1개: 대소문자·뒤 공백까지 정확히 같은 행만 (1, 3, 5)")
    void singleFilterIsExact() throws Exception {
        assertThat(rowNos(rows(Map.of("filter." + station, "Gangnam")))).containsExactly(1, 3, 5);
    }

    @Test
    @DisplayName("필터 2개는 AND (1, 5)")
    void filtersAreAnded() throws Exception {
        assertThat(rowNos(rows(Map.of("filter." + station, "Gangnam", "filter." + line, "2")))).containsExactly(1, 5);
    }

    @Test
    @DisplayName("필터 + 페이징: size 1로 넘기면 1 → 3 → 5, 마지막 hasNext=false")
    void filterWithPaging() throws Exception {
        assertThat(allPages(Map.of("filter." + station, "Gangnam", "size", "1")))
                .containsExactly(List.of(1), List.of(3), List.of(5));
    }

    @Test
    @DisplayName("빈 값 필터는 빈 칸인 행을 찾는다 (1, 3, 6)")
    void emptyValueFilter() throws Exception {
        assertThat(rowNos(rows(Map.of("filter." + memo, "")))).containsExactly(1, 3, 6);
    }

    @Test
    @DisplayName("맞는 행이 없거나 SQL 조각 같은 값이면 빈 목록, hasNext=false")
    void noMatch() throws Exception {
        for (String value : List.of("없는역", "' OR 1=1 --", "Gangnam' OR '1'='1")) {
            rows(Map.of("filter." + station, value))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.rows", hasSize(0)))
                    .andExpect(jsonPath("$.hasNext").value(false));
        }
    }

    @Test
    @DisplayName("다른 데이터셋의 행은 섞이지 않는다 (같은 값이 있는 other의 행이 안 나옴)")
    void onlyKeyDatasetRows() throws Exception {
        String response = body(rows(Map.of()).andExpect(status().isOk()));
        assertThat(response).doesNotContain("\"other\"");
        assertThat(rowNos(rows(Map.of("filter." + memo, "other")))).isEmpty();
    }

    // ---------- 400 ----------

    @Test
    @DisplayName("400: 없는 컬럼, filter. 접두사 없는 파라미터, 같은 필터 두 번, 빈 컬럼명")
    void invalidFilterParams() throws Exception {
        rows(Map.of("filter.nothing", "x")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        rows(Map.of(station, "Gangnam")).andExpect(status().isBadRequest());
        rows(Map.of("filter.", "x")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/open-api/v1/datasets/{id}/rows", dataset)
                        .header(ApiKeyAuthenticationFilter.HEADER, rawKey)
                        .param("filter." + station, "Gangnam", "Seocho"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("size 경계: 1과 1000은 200, 0·1001·숫자 아님은 400")
    void sizeBoundary() throws Exception {
        rows(Map.of("size", "1")).andExpect(status().isOk()).andExpect(jsonPath("$.rows", hasSize(1)));
        rows(Map.of("size", "1000")).andExpect(status().isOk()).andExpect(jsonPath("$.rows", hasSize(6)));
        for (String size : List.of("0", "1001", "-1", "abc", "")) {
            rows(Map.of("size", size)).andExpect(status().isBadRequest());
        }
    }

    @Test
    @DisplayName("위조·손상된 cursor는 400")
    void invalidCursor() throws Exception {
        for (String cursor : List.of("not-base64!", "", "dj", "YWJj", "x".repeat(100))) {
            rows(Map.of("cursor", cursor)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
    }

    // ---------- 409: 재업로드 ----------

    @Test
    @DisplayName("페이지를 넘기는 사이 재업로드되면 이전 cursor는 409 CURSOR_EXPIRED, cursor 없이 다시 조회하면 새 버전")
    void cursorExpiresAfterReload() throws Exception {
        String cursor = JsonPath.read(body(rows(Map.of("size", "2")).andExpect(status().isOk())), "$.nextCursor");

        fixture.upload(ownerP, dataset, "station,line,memo\nYeoksam,2,\n");

        rows(Map.of("size", "2", "cursor", cursor))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CURSOR_EXPIRED"));
        rows(Map.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.datasetVersion").value(2))
                .andExpect(jsonPath("$.rows", hasSize(1)));
    }

    // ---------- 접근 범위 ----------

    @Test
    @DisplayName("키의 데이터셋이 아니면 404, 폐기되면 404, 키 없으면 401")
    void accessScope() throws Exception {
        mockMvc.perform(get("/open-api/v1/datasets/{id}/rows", other).header(ApiKeyAuthenticationFilter.HEADER, rawKey))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/open-api/v1/datasets/{id}/rows", dataset))
                .andExpect(status().isUnauthorized());

        fixture.deprecate(ownerP, dataset);
        rows(Map.of()).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("404가 400보다 먼저: 다른 데이터셋에 잘못된 파라미터를 보내도 404 (존재 여부만 드러나지 않게)")
    void notFoundBeforeValidation() throws Exception {
        mockMvc.perform(get("/open-api/v1/datasets/{id}/rows", other).header(ApiKeyAuthenticationFilter.HEADER, rawKey)
                        .param("size", "0").param("filter.nothing", "x"))
                .andExpect(status().isNotFound());
    }

    // ---------- 쿼리 수 ----------

    @Test
    @DisplayName("행 조회 서비스는 필터·size와 관계없이 쿼리 3개 (데이터셋, 컬럼, 행)")
    void queryCount() {
        long keyId = jdbcTemplate.queryForObject(
                "SELECT k.id FROM api_key k JOIN api_application a ON a.id = k.application_id WHERE a.dataset_id = ?", Long.class, dataset);
        OpenApiPrincipal principal = new OpenApiPrincipal(keyId, dataset, TenantPlan.FREE);

        var all = statementCounter.count(() -> datasetService.rows(principal, dataset, RowFilters.none(), 1000, null));
        var filtered = statementCounter.count(() -> datasetService.rows(principal, dataset,
                RowFilters.of(Map.of(station, "Gangnam", line, "2")), 1, null));

        assertThat(all.result().rows()).hasSize(6);
        assertThat(all.statements()).isEqualTo(3);
        assertThat(filtered.result().rows()).hasSize(1);
        assertThat(filtered.statements()).isEqualTo(3);
    }

    // ---------- helpers ----------

    private ResultActions rows(Map<String, String> params) throws Exception {
        MockHttpServletRequestBuilder request = get("/open-api/v1/datasets/{id}/rows", dataset)
                .header(ApiKeyAuthenticationFilter.HEADER, rawKey);
        params.forEach(request::param);
        return mockMvc.perform(request);
    }

    private static List<Integer> rowNos(ResultActions actions) throws Exception {
        return JsonPath.read(body(actions.andExpect(status().isOk())), "$.rows[*].rowNo");
    }

    /** cursor를 따라 끝까지 읽고 페이지별 row_no 목록을 돌려준다. 마지막 페이지는 hasNext=false·nextCursor null이어야 한다. */
    private List<List<Integer>> allPages(Map<String, String> params) throws Exception {
        List<List<Integer>> pages = new ArrayList<>();
        String cursor = null;
        for (int i = 0; i < 20; i++) {
            Map<String, String> pageParams = new java.util.HashMap<>(params);
            if (cursor != null) {
                pageParams.put("cursor", cursor);
            }
            String response = body(rows(pageParams).andExpect(status().isOk()));
            pages.add(JsonPath.read(response, "$.rows[*].rowNo"));
            boolean hasNext = JsonPath.read(response, "$.hasNext");
            cursor = JsonPath.read(response, "$.nextCursor");
            if (!hasNext) {
                assertThat(cursor).isNull();
                return pages;
            }
            assertThat(cursor).isNotNull();
        }
        throw new AssertionError("페이지가 끝나지 않습니다");
    }
}
