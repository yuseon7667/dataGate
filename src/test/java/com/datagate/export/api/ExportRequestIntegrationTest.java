package com.datagate.export.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.openapi.support.OpenApiFixture;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.datagate.openapi.support.OpenApiFixture.body;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 다운로드 요청·상태 조회 (FR-11 PR A): 202 + jobId, 중복 요청 방지, 다른 키의 작업 숨김.
 *
 * <p>P가 데이터셋을 제공하고 C와 D가 각각 키를 받는다. C와 D의 키는 같은 데이터셋을 가리킨다.
 * <p>@Transactional을 걸지 않는다. 동시 요청이 각자 커밋해야 UNIQUE 경쟁이 생긴다. 끝나면 직접 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class ExportRequestIntegrationTest {

    private static final String[] TENANTS = {"exp-p", "exp-c", "exp-d"};
    private static final long MISSING_ID = 999_999_999L;
    private static final int THREADS = 8;

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    private OpenApiFixture fixture;
    private String ownerP;
    private Long dataset;
    private String keyC;
    private String keyD;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new OpenApiFixture(mockMvc, jdbcTemplate);
        ownerP = fixture.ownerToken("exp-p");
        String ownerC = fixture.ownerToken("exp-c");
        String ownerD = fixture.ownerToken("exp-d");
        dataset = fixture.publishedDataset(ownerP, "다운로드 대상", "id,name\n1,a\n2,b\n");
        keyC = fixture.issuedKey(ownerC, ownerP, dataset);
        keyD = fixture.issuedKey(ownerD, ownerP, dataset);
    }

    @AfterEach
    void tearDown() {
        // export_job이 api_key·dataset을 FK로 참조하므로 먼저 지운다
        jdbcTemplate.update("""
                DELETE j FROM export_job j JOIN dataset d ON d.id = j.dataset_id JOIN tenant t ON t.id = d.tenant_id
                 WHERE t.code = 'exp-p'
                """);
        fixture.cleanUp(TENANTS);
    }

    // ---------- 요청·조회 ----------

    @Test
    @DisplayName("요청하면 202, PENDING 작업, Location이 오고 그 주소로 상태를 조회할 수 있다")
    void requestAndGet() throws Exception {
        ResultActions accepted = request(keyC, "req-1", "CSV")
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.format").value("CSV"))
                .andExpect(jsonPath("$.datasetId").value(dataset));
        long jobId = jobId(accepted);
        accepted.andExpect(header().string("Location", "/open-api/v1/exports/" + jobId));

        getJob(keyC, jobId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobId").value(jobId))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.datasetVersion").isEmpty())
                .andExpect(jsonPath("$.completedAt").isEmpty());
    }

    @Test
    @DisplayName("파일 경로와 실패 원인은 응답에 나오지 않는다")
    void internalFieldsAreHidden() throws Exception {
        long jobId = jobId(request(keyC, "req-1", "CSV"));
        jdbcTemplate.update("UPDATE export_job SET status = 'FAILED', file_path = '/srv/secret', error_message = 'db-host-1' WHERE id = ?", jobId);

        assertThat(body(getJob(keyC, jobId).andExpect(status().isOk())))
                .contains("FAILED").doesNotContain("secret", "db-host-1");
    }

    // ---------- 중복 요청 ----------

    @Test
    @DisplayName("같은 Idempotency-Key로 다시 요청하면 202와 같은 jobId, 작업은 1개")
    void sameKeyReturnsSameJob() throws Exception {
        long first = jobId(request(keyC, "req-1", "CSV").andExpect(status().isAccepted()));
        long second = jobId(request(keyC, "req-1", "CSV").andExpect(status().isAccepted()));

        assertThat(second).isEqualTo(first);
        assertThat(jobCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("Idempotency-Key가 다르면(대소문자만 달라도) 다른 작업이다")
    void differentKeysCreateDifferentJobs() throws Exception {
        long lower = jobId(request(keyC, "req-a", "CSV"));
        long upper = jobId(request(keyC, "REQ-A", "CSV").andExpect(status().isAccepted()));

        assertThat(upper).isNotEqualTo(lower);
        assertThat(jobCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("같은 Idempotency-Key로 다른 형식을 요청하면 409, 기존 작업은 그대로")
    void sameKeyDifferentFormat() throws Exception {
        long jobId = jobId(request(keyC, "req-1", "CSV"));

        request(keyC, "req-1", "ZIP")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        assertThat(jobCount()).isEqualTo(1);
        getJob(keyC, jobId).andExpect(jsonPath("$.format").value("CSV"));
    }

    @Test
    @DisplayName("같은 요청 8개가 동시에 와도 모두 202에 같은 jobId, 작업은 1개")
    void concurrentSameRequests() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        try {
            CyclicBarrier barrier = new CyclicBarrier(THREADS);
            List<Future<Long>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return jobId(request(keyC, "req-race", "CSV").andExpect(status().isAccepted()));
                }));
            }
            Set<Long> jobIds = new HashSet<>();
            for (Future<Long> future : futures) {
                jobIds.add(future.get(30, TimeUnit.SECONDS));
            }
            assertThat(jobIds).hasSize(1);
            assertThat(jobCount()).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    // ---------- API 키별 격리 ----------

    @Test
    @DisplayName("다른 API 키가 같은 Idempotency-Key를 써도 서로 다른 작업이고, 남의 작업은 없는 작업과 같은 404")
    void jobsAreIsolatedByApiKey() throws Exception {
        long jobC = jobId(request(keyC, "req-1", "CSV"));
        long jobD = jobId(request(keyD, "req-1", "ZIP").andExpect(status().isAccepted()));
        assertThat(jobD).isNotEqualTo(jobC);

        String missing = body(getJob(keyD, MISSING_ID).andExpect(status().isNotFound()));
        assertThat(body(getJob(keyD, jobC).andExpect(status().isNotFound()))).isEqualTo(missing).contains("NOT_FOUND");
        getJob(keyD, jobD).andExpect(status().isOk());
    }

    @Test
    @DisplayName("API 키가 없으면 요청·조회 모두 401")
    void unauthorized() throws Exception {
        mockMvc.perform(exportRequest(dataset, "req-1", "{\"format\":\"CSV\"}")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/open-api/v1/exports/1")).andExpect(status().isUnauthorized());
        assertThat(jobCount()).isZero();
    }

    // ---------- 404·400 ----------

    @Test
    @DisplayName("키의 데이터셋이 아니거나 폐기된 데이터셋이면 404, 작업을 만들지 않는다")
    void inaccessibleDataset() throws Exception {
        Long other = fixture.publishedDataset(ownerP, "다른 공개", "id\n1\n");
        for (Long id : List.of(other, MISSING_ID)) {
            mockMvc.perform(exportRequest(id, "req-1", "{\"format\":\"CSV\"}").header("X-API-Key", keyC))
                    .andExpect(status().isNotFound());
        }
        fixture.deprecate(ownerP, dataset);
        request(keyC, "req-1", "CSV").andExpect(status().isNotFound());

        assertThat(jobCount()).isZero();
    }

    @Test
    @DisplayName("Idempotency-Key가 없거나 101자면 400, 100자는 202")
    void invalidIdempotencyKey() throws Exception {
        mockMvc.perform(post("/open-api/v1/datasets/{id}/exports", dataset).header("X-API-Key", keyC)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"CSV\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        request(keyC, "a".repeat(101), "CSV").andExpect(status().isBadRequest());
        assertThat(jobCount()).isZero();

        request(keyC, "a".repeat(100), "CSV").andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("format이 없거나 지원하지 않는 값이면 400")
    void invalidFormat() throws Exception {
        for (String content : List.of("{}", "{\"format\":null}", "{\"format\":\"XLSX\"}", "")) {
            mockMvc.perform(exportRequest(dataset, "req-1", content).header("X-API-Key", keyC))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("INVALID_INPUT"));
        }
        assertThat(jobCount()).isZero();
    }

    // ---------- helpers ----------

    private ResultActions request(String apiKey, String idempotencyKey, String format) throws Exception {
        return mockMvc.perform(exportRequest(dataset, idempotencyKey, "{\"format\":\"" + format + "\"}").header("X-API-Key", apiKey));
    }

    private static MockHttpServletRequestBuilder exportRequest(Long datasetId, String idempotencyKey, String content) {
        return post("/open-api/v1/datasets/{id}/exports", datasetId)
                .header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON).content(content);
    }

    private ResultActions getJob(String apiKey, long jobId) throws Exception {
        return mockMvc.perform(get("/open-api/v1/exports/{id}", jobId).header("X-API-Key", apiKey));
    }

    private static long jobId(ResultActions actions) throws Exception {
        return ((Number) JsonPath.read(body(actions), "$.jobId")).longValue();
    }

    private int jobCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM export_job j JOIN dataset d ON d.id = j.dataset_id"
                + " JOIN tenant t ON t.id = d.tenant_id WHERE t.code = 'exp-p'", Integer.class);
    }
}
