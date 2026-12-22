package com.datagate.usage.application;

import com.datagate.TestcontainersConfiguration;
import com.datagate.openapi.infra.RedisRateLimitCounter;
import com.datagate.usage.support.UsageFixture;
import com.datagate.usage.support.UsageFixture.IssuedKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 집계 배치 통합 테스트 (FR-10): 실제 Redis·MySQL(Testcontainers), 실제 FR-09 카운터로 만든 키를 집계한다.
 *
 * <p>테넌트 P가 데이터셋을 공개하고 C·D가 각각 키를 받는다. 날짜는 다른 테스트가 쓰지 않는 2026-11-30.
 * 테스트 프로필은 cron이 "-"라 스케줄러가 스스로 돌지 않는다. {@code aggregate(date)}를 직접 부른다. @Transactional 없음.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class UsageAggregationIntegrationTest {

    private static final String CODE_P = "ua-p";
    private static final String CODE_C = "ua-c";
    private static final String CODE_D = "ua-d";
    private static final LocalDate DAY = LocalDate.of(2026, 11, 30);
    private static final long LIMIT = 1000;

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    RedisRateLimitCounter counter;

    @Autowired
    UsageAggregationService aggregationService;

    @Value("${datagate.usage.aggregate-cron}")
    String cron;

    private UsageFixture fixture;
    private IssuedKey keyC;
    private IssuedKey keyD;
    private Long tenantP;
    private Long tenantC;
    private Long tenantD;

    @BeforeEach
    void setUp() throws Exception {
        fixture = new UsageFixture(mockMvc, jdbcTemplate, redis);
        String ownerP = fixture.openApi().ownerToken(CODE_P);
        String tokenC = fixture.openApi().ownerToken(CODE_C);
        String tokenD = fixture.openApi().ownerToken(CODE_D);
        Long datasetId = fixture.openApi().publishedDataset(ownerP, "사용량", UsageFixture.CSV);
        keyC = fixture.issue(tokenC, CODE_C, ownerP, datasetId);
        keyD = fixture.issue(tokenD, CODE_D, ownerP, datasetId);
        tenantP = fixture.tenantId(CODE_P);
        tenantC = fixture.tenantId(CODE_C);
        tenantD = fixture.tenantId(CODE_D);
    }

    @AfterEach
    void tearDown() {
        fixture.cleanUp(CODE_P, CODE_C, CODE_D);
    }

    private void call(IssuedKey key, LocalDate date, int times) {
        for (int i = 0; i < times; i++) {
            counter.incrementIfBelow(key.apiKeyId(), date, LIMIT);
        }
    }

    private List<Map<String, Object>> rows() {
        return jdbcTemplate.queryForList("""
                SELECT api_key_id, usage_date, owner_tenant_id, applicant_tenant_id, call_count FROM usage_daily
                 WHERE api_key_id IN (?, ?) ORDER BY api_key_id, usage_date
                """, keyC.apiKeyId(), keyD.apiKeyId());
    }

    private Long stored(IssuedKey key, LocalDate date) {
        List<Long> values = jdbcTemplate.queryForList(
                "SELECT call_count FROM usage_daily WHERE api_key_id = ? AND usage_date = ?", Long.class, key.apiKeyId(), date);
        return values.isEmpty() ? null : values.getFirst();
    }

    @Test
    @DisplayName("FR-09 카운터 값을 키별로 저장하고 두 테넌트 컬럼을 채운다. 두 번 돌려도 행·값이 같다(멱등)")
    void aggregatesAndIsIdempotent() {
        call(keyC, DAY, 3);
        call(keyD, DAY, 2);

        UsageAggregationResult first = aggregationService.aggregate(DAY);
        List<Map<String, Object>> afterFirst = rows();
        UsageAggregationResult second = aggregationService.aggregate(DAY);

        assertThat(first).isEqualTo(new UsageAggregationResult(DAY, 2, 0, false));
        assertThat(second).isEqualTo(first);
        assertThat(rows()).isEqualTo(afterFirst);
        assertThat(afterFirst).containsExactly(
                Map.of("api_key_id", keyC.apiKeyId(), "usage_date", java.sql.Date.valueOf(DAY),
                        "owner_tenant_id", tenantP, "applicant_tenant_id", tenantC, "call_count", 3L),
                Map.of("api_key_id", keyD.apiKeyId(), "usage_date", java.sql.Date.valueOf(DAY),
                        "owner_tenant_id", tenantP, "applicant_tenant_id", tenantD, "call_count", 2L));
    }

    @Test
    @DisplayName("다시 돌리면 Redis 값으로 덮어쓴다 (3 → 호출 2번 더 → 5, 누적 8이 아님)")
    void rerunOverwritesWithLatestValue() {
        call(keyC, DAY, 3);
        aggregationService.aggregate(DAY);

        call(keyC, DAY, 2);   // 자정 직전 요청이 자정 뒤에 반영된 경우 같은 상황
        aggregationService.aggregate(DAY);

        assertThat(stored(keyC, DAY)).isEqualTo(5L);
    }

    @Test
    @DisplayName("그날 키만 집계한다: 전날·다음 날 키는 무시, 그날 호출 없는 키는 행이 없다(0행 안 만듦)")
    void onlyThatDate() {
        call(keyC, DAY.minusDays(1), 4);
        call(keyC, DAY.plusDays(1), 6);
        call(keyD, DAY, 1);

        UsageAggregationResult result = aggregationService.aggregate(DAY);

        assertThat(result.saved()).isEqualTo(1);
        assertThat(stored(keyD, DAY)).isEqualTo(1L);
        assertThat(stored(keyC, DAY)).isNull();
        assertThat(stored(keyC, DAY.minusDays(1))).isNull();
        assertThat(stored(keyC, DAY.plusDays(1))).isNull();
    }

    @Test
    @DisplayName("Redis 키가 사라진 뒤(재시작 등) 다시 돌려도 이미 저장한 값을 0으로 덮지 않는다")
    void keepsStoredValueWhenRedisKeyIsGone() {
        call(keyC, DAY, 3);
        aggregationService.aggregate(DAY);

        redis.delete(RedisRateLimitCounter.key(keyC.apiKeyId(), DAY));
        UsageAggregationResult rerun = aggregationService.aggregate(DAY);

        assertThat(rerun.saved()).isZero();
        assertThat(stored(keyC, DAY)).isEqualTo(3L);
    }

    @Test
    @DisplayName("api_key에 없는 ID의 키는 건너뛰고 나머지는 저장한다 (FK 오류로 전체가 실패하지 않음)")
    void skipsUnknownKey() {
        long unknownId = 8_000_000_000_000L;
        String unknownKey = RedisRateLimitCounter.key(unknownId, DAY);
        redis.opsForValue().set(unknownKey, "4");
        call(keyC, DAY, 1);
        try {
            UsageAggregationResult result = aggregationService.aggregate(DAY);

            assertThat(result).isEqualTo(new UsageAggregationResult(DAY, 1, 1, false));
            assertThat(stored(keyC, DAY)).isEqualTo(1L);
            assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM usage_daily WHERE api_key_id = ?", Long.class, unknownId))
                    .isZero();
        } finally {
            redis.delete(unknownKey);
        }
    }

    @Test
    @DisplayName("테스트 프로필은 집계 cron이 꺼져 있다 (\"-\")")
    void cronDisabledInTests() {
        assertThat(cron).isEqualTo("-");
    }
}
