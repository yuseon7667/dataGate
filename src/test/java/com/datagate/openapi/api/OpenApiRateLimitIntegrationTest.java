package com.datagate.openapi.api;

import com.datagate.TestcontainersConfiguration;
import com.datagate.apikey.domain.ApiKeyGenerator;
import com.datagate.openapi.domain.RateLimitWindow;
import com.datagate.openapi.infra.RedisRateLimitCounter;
import com.datagate.openapi.support.MutableClock;
import com.datagate.openapi.support.OpenApiFixture;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Open API 사용량 제한 (FR-09) 통합 테스트: 실제 MySQL·Redis(Testcontainers), 실제 보안 체인.
 *
 * <p>한도는 이 클래스에서만 FREE 3 / BASIC 5로 낮춘다 (test 프로필은 운영 값 그대로라 FR-08 테스트가 429에 걸리지 않는다).
 * 시각은 {@link MutableClock}으로 고정해 자정을 넘기는 상황을 만든다.
 * 테넌트 P가 데이터셋을 공개하고, C(FREE)가 키를 받는다.
 */
@SpringBootTest(properties = {
        "datagate.rate-limit.daily-limits.FREE=3",
        "datagate.rate-limit.daily-limits.BASIC=5",
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({TestcontainersConfiguration.class, OpenApiRateLimitIntegrationTest.ClockConfig.class})
class OpenApiRateLimitIntegrationTest {

    private static final String CODE_P = "rl-p";
    private static final String CODE_C = "rl-c";
    private static final String CODE_C2 = "rl-c2";
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String CSV = "station,line\nGangnam,2\nSeocho,2\n";

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(Instant.now(), ZoneId.systemDefault());
        }
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    MutableClock clock;

    private OpenApiFixture fixture;
    private String ownerToken;
    private Long dataset;
    private String rawKey;
    private final List<Long> keyIds = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        clock.set(Instant.now());
        fixture = new OpenApiFixture(mockMvc, jdbcTemplate);
        ownerToken = fixture.ownerToken(CODE_P);
        dataset = fixture.publishedDataset(ownerToken, "역 목록", CSV);
        rawKey = issueKey(CODE_C);
    }

    @AfterEach
    void cleanUp() {
        for (Long id : keyIds) {
            redis.delete(redis.keys("rate:" + id + ":*"));
        }
        fixture.cleanUp(CODE_P, CODE_C, CODE_C2);
    }

    private String issueKey(String applicantCode) throws Exception {
        String key = fixture.issuedKey(fixture.ownerToken(applicantCode), ownerToken, dataset);
        keyIds.add(jdbcTemplate.queryForObject("SELECT id FROM api_key WHERE key_hash = ?", Long.class, ApiKeyGenerator.hash(key)));
        return key;
    }

    private ResultActions call(String key) throws Exception {
        return call(key, dataset);
    }

    private ResultActions call(String key, long datasetId) throws Exception {
        return mockMvc.perform(get("/open-api/v1/datasets/{id}/rows", datasetId).header(ApiKeyAuthenticationFilter.HEADER, key));
    }

    private long expectedReset() {
        return RateLimitWindow.of(clock.instant(), SEOUL).resetAt().getEpochSecond();
    }

    private void useUp(String key, int times) throws Exception {
        for (int i = 0; i < times; i++) {
            call(key).andExpect(status().isOk());
        }
    }

    private void setPlan(String tenantCode, String plan) {
        jdbcTemplate.update("UPDATE tenant SET plan = ? WHERE code = ?", plan, tenantCode);
    }

    // ---------- 한도 경계 ----------

    @Test
    @DisplayName("FREE 한도 3: 1·2·3번째 200 (Remaining 2·1·0), 4번째 429, 5번째도 429이고 카운트는 3에서 멈춘다")
    void boundary() throws Exception {
        long reset = expectedReset();
        for (int expectedRemaining = 2; expectedRemaining >= 0; expectedRemaining--) {
            call(rawKey).andExpect(status().isOk())
                    .andExpect(header().string("X-RateLimit-Limit", "3"))
                    .andExpect(header().string("X-RateLimit-Remaining", String.valueOf(expectedRemaining)))
                    .andExpect(header().string("X-RateLimit-Reset", String.valueOf(reset)))
                    .andExpect(header().doesNotExist("Retry-After"));
        }

        long retryAfter = RateLimitWindow.of(clock.instant(), SEOUL).secondsUntilReset(clock.instant());
        for (int i = 0; i < 2; i++) {
            call(rawKey).andExpect(status().isTooManyRequests())
                    .andExpect(header().string("X-RateLimit-Limit", "3"))
                    .andExpect(header().string("X-RateLimit-Remaining", "0"))
                    .andExpect(header().string("X-RateLimit-Reset", String.valueOf(reset)))
                    .andExpect(header().string("Retry-After", String.valueOf(retryAfter)))
                    .andExpect(jsonPath("$.code").value("RATE_LIMIT_EXCEEDED"))
                    .andExpect(jsonPath("$.message").value("일일 호출 한도를 초과했습니다."));
        }

        String counterKey = RedisRateLimitCounter.key(keyIds.getFirst(), RateLimitWindow.of(clock.instant(), SEOUL).date());
        assertThat(redis.opsForValue().get(counterKey)).isEqualTo("3");
    }

    @Test
    @DisplayName("메타 조회와 행 조회는 같은 한도를 나눠 쓴다")
    void sharedAcrossEndpoints() throws Exception {
        mockMvc.perform(get("/open-api/v1/datasets/{id}", dataset).header(ApiKeyAuthenticationFilter.HEADER, rawKey))
                .andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Remaining", "2"));

        call(rawKey).andExpect(header().string("X-RateLimit-Remaining", "1"));
    }

    // ---------- 창 ----------

    @Test
    @DisplayName("23:59:59 KST에 한도를 다 쓰면 429(Retry-After 1), 1초 뒤 00:00:00에는 다시 200 (Remaining 2)")
    void nextDayResets() throws Exception {
        Instant lastSecond = RateLimitWindow.of(clock.instant(), SEOUL).resetAt().minusSeconds(1);
        clock.set(lastSecond);
        useUp(rawKey, 3);
        call(rawKey).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1"));

        clock.advance(Duration.ofSeconds(1));

        call(rawKey).andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Remaining", "2"))
                .andExpect(header().string("X-RateLimit-Reset", String.valueOf(lastSecond.plusSeconds(1 + 86_400).getEpochSecond())));
    }

    // ---------- 세는 대상 ----------

    @Test
    @DisplayName("키마다 따로 센다: C가 한도를 다 써도 같은 데이터셋의 C2 키는 200")
    void perKey() throws Exception {
        useUp(rawKey, 3);
        call(rawKey).andExpect(status().isTooManyRequests());

        String otherKey = issueKey(CODE_C2);

        call(otherKey).andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Remaining", "2"));
    }

    @Test
    @DisplayName("401(키 없음·틀린 키)은 세지 않고 사용량 헤더도 없다")
    void unauthorizedNotCounted() throws Exception {
        for (int i = 0; i < 5; i++) {
            call("dg_wrong-key").andExpect(status().isUnauthorized())
                    .andExpect(header().doesNotExist("X-RateLimit-Remaining"));
        }
        mockMvc.perform(get("/open-api/v1/datasets/{id}/rows", dataset)).andExpect(status().isUnauthorized())
                .andExpect(header().doesNotExist("X-RateLimit-Remaining"));

        call(rawKey).andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Remaining", "2"));
    }

    @Test
    @DisplayName("인증을 통과한 404·400은 센다 (컨트롤러까지 간 호출)")
    void notFoundAndBadRequestCounted() throws Exception {
        call(rawKey, dataset + 1_000_000).andExpect(status().isNotFound())
                .andExpect(header().string("X-RateLimit-Remaining", "2"));
        mockMvc.perform(get("/open-api/v1/datasets/{id}/rows", dataset).header(ApiKeyAuthenticationFilter.HEADER, rawKey)
                        .param("size", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(header().string("X-RateLimit-Remaining", "1"));

        call(rawKey).andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Remaining", "0"));
    }

    // ---------- 요금제 ----------

    @Test
    @DisplayName("한도는 신청 테넌트 요금제를 따른다: 소유 테넌트가 PRO여도 FREE 3, 신청 테넌트를 BASIC으로 바꾸면 다음 호출부터 5")
    void limitFollowsApplicantPlan() throws Exception {
        setPlan(CODE_P, "PRO");
        call(rawKey).andExpect(header().string("X-RateLimit-Limit", "3"))
                .andExpect(header().string("X-RateLimit-Remaining", "2"));

        setPlan(CODE_C, "BASIC");
        call(rawKey).andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Limit", "5"))
                .andExpect(header().string("X-RateLimit-Remaining", "3"));
    }

    @Test
    @DisplayName("FREE로 한도를 다 쓴 뒤 BASIC으로 올리면 같은 날 남은 만큼 더 호출할 수 있다 (카운트는 유지)")
    void upgradeSameDay() throws Exception {
        useUp(rawKey, 3);
        call(rawKey).andExpect(status().isTooManyRequests());

        setPlan(CODE_C, "BASIC");

        call(rawKey).andExpect(status().isOk()).andExpect(header().string("X-RateLimit-Remaining", "1"));
        call(rawKey).andExpect(status().isOk()).andExpect(header().string("X-RateLimit-Remaining", "0"));
        call(rawKey).andExpect(status().isTooManyRequests());
    }

    // ---------- 동시성 ----------

    @Test
    @DisplayName("20개를 동시에 보내도 정확히 3개만 200, 17개는 429 (확인과 증가가 원자적)")
    void concurrentRequests() throws Exception {
        int threads = 20;
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            Callable<Integer> task = () -> {
                start.await();
                return call(rawKey).andReturn().getResponse().getStatus();
            };
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(task));
            }
            start.countDown();

            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> f : futures) {
                statuses.add(f.get());
            }
            assertThat(statuses).filteredOn(s -> s == 200).hasSize(3);
            assertThat(statuses).filteredOn(s -> s == 429).hasSize(17);
        }
    }
}
