package com.datagate.export.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.openapi.support.MutableClock;
import com.datagate.openapi.support.OpenApiFixture;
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
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 키별 다운로드 작업 수 제한 (FR-11 PR D). 한도는 application.yml의 기본값 5개를 그대로 쓴다.
 * 동시 요청이 각자 커밋해야 하므로 @Transactional을 걸지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, ExportLimitIntegrationTest.ClockConfig.class})
class ExportLimitIntegrationTest {

    private static final String[] TENANTS = {"exp-l-p", "exp-l-c", "exp-l-d"};
    private static final Instant NOW = Instant.parse("2026-12-29T03:00:00Z");
    private static final int LIMIT = 5;

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock testClock() {
            return new MutableClock(NOW, ZoneId.of("Asia/Seoul"));
        }
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    MutableClock clock;

    @Autowired
    PlatformTransactionManager transactionManager;

    private OpenApiFixture fixture;
    private Long dataset;
    private String keyC;
    private String keyD;

    @BeforeEach
    void setUp() throws Exception {
        clock.set(NOW);
        fixture = new OpenApiFixture(mockMvc, jdbcTemplate);
        String ownerP = fixture.ownerToken("exp-l-p");
        dataset = fixture.publishedDataset(ownerP, "제한 대상", "id,name\n1,a\n");
        keyC = fixture.issuedKey(fixture.ownerToken("exp-l-c"), ownerP, dataset);
        keyD = fixture.issuedKey(fixture.ownerToken("exp-l-d"), ownerP, dataset);
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("""
                DELETE j FROM export_job j JOIN dataset d ON d.id = j.dataset_id JOIN tenant t ON t.id = d.tenant_id
                 WHERE t.code = 'exp-l-p'
                """);
        fixture.cleanUp(TENANTS);
    }

    @Test
    @DisplayName("5번째까지 202, 6번째는 429 EXPORT_LIMIT_EXCEEDED이고 작업이 생기지 않는다")
    void limitBoundary() throws Exception {
        fillLimit();

        request(keyC, "over").andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("EXPORT_LIMIT_EXCEEDED"));
        assertThat(jobCount()).isEqualTo(LIMIT);
    }

    @Test
    @DisplayName("한도가 차 있어도 같은 Idempotency-Key 재요청은 202와 기존 작업")
    void replayIsNotLimited() throws Exception {
        List<Long> jobIds = fillLimit();

        assertThat(jobId(request(keyC, "r0").andExpect(status().isAccepted()))).isEqualTo(jobIds.getFirst());
    }

    @Test
    @DisplayName("한 키의 한도가 차도 다른 키는 요청할 수 있다")
    void otherKeyIsNotAffected() throws Exception {
        fillLimit();

        request(keyD, "r0").andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("PROCESSING은 세고, FAILED는 세지 않는다")
    void countsByStatus() throws Exception {
        long jobId = fillLimit().getFirst();

        jdbcTemplate.update("UPDATE export_job SET status = 'PROCESSING' WHERE id = ?", jobId);
        request(keyC, "next").andExpect(status().isTooManyRequests());

        jdbcTemplate.update("UPDATE export_job SET status = 'FAILED' WHERE id = ?", jobId);
        request(keyC, "next").andExpect(status().isAccepted());
        request(keyC, "next2").andExpect(status().isTooManyRequests());
    }

    @Test
    @DisplayName("완료된 작업은 만료 직전까지 세고 만료 시각 정각부터 세지 않는다")
    void completedCountsUntilExpiry() throws Exception {
        long jobId = fillLimit().getFirst();
        LocalDateTime expiresAt = LocalDateTime.ofInstant(NOW, clock.getZone()).plusHours(1);
        jdbcTemplate.update("UPDATE export_job SET status = 'COMPLETED', expires_at = ? WHERE id = ?", expiresAt, jobId);

        clock.set(NOW.plusSeconds(3599));
        request(keyC, "next").andExpect(status().isTooManyRequests());

        clock.set(NOW.plusSeconds(3600));
        request(keyC, "next").andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("같은 키로 서로 다른 요청 8개가 동시에 와도 정확히 5개만 등록된다")
    void concurrentRequestsDoNotExceedLimit() throws Exception {
        int threads = 8;
        CyclicBarrier barrier = new CyclicBarrier(threads);
        List<Integer> statuses = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                String idempotencyKey = "c" + i;
                futures.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    return request(keyC, idempotencyKey).andReturn().getResponse().getStatus();
                }));
            }
            for (Future<Integer> future : futures) {
                statuses.add(future.get(20, TimeUnit.SECONDS));
            }
        }

        assertThat(statuses).containsOnly(202, 429);
        assertThat(statuses).filteredOn(s -> s == 202).hasSize(LIMIT);
        assertThat(jobCount()).isEqualTo(LIMIT);
    }

    @Test
    @DisplayName("한 키의 요청이 처리 중이어도 다른 키의 요청은 기다리지 않는다")
    void locksOnlyOwnKey() throws Exception {
        long jobId = jobId(request(keyC, "r0").andExpect(status().isAccepted()));

        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            jdbcTemplate.queryForList("SELECT k.id FROM api_key k WHERE k.id = (SELECT api_key_id FROM export_job WHERE id = ?) FOR UPDATE", jobId);
            int status = CompletableFuture.supplyAsync(() -> {
                try {
                    return request(keyD, "r0").andReturn().getResponse().getStatus();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }).orTimeout(10, TimeUnit.SECONDS).join();
            assertThat(status).isEqualTo(202);
        });
    }

    private List<Long> fillLimit() throws Exception {
        List<Long> jobIds = new ArrayList<>();
        for (int i = 0; i < LIMIT; i++) {
            jobIds.add(jobId(request(keyC, "r" + i).andExpect(status().isAccepted())));
        }
        return jobIds;
    }

    private ResultActions request(String apiKey, String idempotencyKey) throws Exception {
        return mockMvc.perform(post("/open-api/v1/datasets/{id}/exports", dataset)
                .header("X-API-Key", apiKey).header("Idempotency-Key", idempotencyKey)
                .contentType(MediaType.APPLICATION_JSON).content("{\"format\":\"CSV\"}"));
    }

    private static long jobId(ResultActions actions) throws Exception {
        return ((Number) JsonPath.read(OpenApiFixture.body(actions), "$.jobId")).longValue();
    }

    private int jobCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM export_job WHERE dataset_id = ?", Integer.class, dataset);
    }
}
