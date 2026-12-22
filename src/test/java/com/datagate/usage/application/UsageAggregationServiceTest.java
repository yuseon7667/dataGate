package com.datagate.usage.application;

import com.datagate.common.tenant.TenantContext;
import com.datagate.openapi.application.RateLimitProperties;
import com.datagate.tenant.domain.TenantPlan;
import com.datagate.usage.application.UsageDailyStore.DailyUsageRow;
import com.datagate.usage.application.UsageDailyStore.KeyTenants;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 집계 서비스 단위 테스트 (FR-10). Redis·DB는 메모리 가짜로 바꿔 장애·건너뛰기·날짜 계산을 본다.
 * 실제 Redis·MySQL과의 동작은 {@code UsageAggregationIntegrationTest}.
 */
class UsageAggregationServiceTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 22);
    private static final RateLimitProperties PROPS = new RateLimitProperties(ZoneId.of("Asia/Seoul"),
            Map.of(TenantPlan.FREE, 1L, TenantPlan.BASIC, 1L, TenantPlan.PRO, 1L));
    // UTC 12/22 16:00 = KST 12/23 01:00 → 어제는 12/22
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-22T16:00:00Z"), ZoneOffset.UTC);

    private final FakeSource source = new FakeSource();
    private final FakeStore store = new FakeStore();
    private final UsageAggregationService service = new UsageAggregationService(source, store, CLOCK, PROPS);

    @Test
    @DisplayName("Redis 장애(DataAccessException)면 예외 없이 끝나고 아무것도 쓰지 않는다 (다음 실행이 재시도)")
    void redisFailureWritesNothing() {
        source.failure = new RedisConnectionFailureException("down");

        UsageAggregationResult result = service.aggregate(DAY);

        assertThat(result.sourceUnavailable()).isTrue();
        assertThat(result.saved()).isZero();
        assertThat(store.upserts).isEmpty();
        assertThat(store.lookups).isZero();
    }

    @Test
    @DisplayName("Redis 쪽에서 DataAccessException이 아닌 예외(버그)는 숨기지 않는다")
    void otherExceptionsPropagate() {
        source.failure = new IllegalStateException("bug");

        assertThatThrownBy(() -> service.aggregate(DAY)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("DB 오류는 Redis 장애로 취급하지 않고 던진다")
    void storeFailurePropagates() {
        source.counts.put(1L, 3L);
        store.tenants.put(1L, new KeyTenants(10L, 20L));
        store.upsertFailure = new DataIntegrityViolationException("fk");

        assertThatThrownBy(() -> service.aggregate(DAY)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("키별로 두 테넌트 ID를 붙여 upsert하고, api_key에 없는 키는 건너뛴다")
    void savesKnownAndSkipsUnknown() {
        source.counts.put(1L, 3L);
        source.counts.put(2L, 5L);
        source.counts.put(999L, 7L);
        store.tenants.put(1L, new KeyTenants(10L, 20L));
        store.tenants.put(2L, new KeyTenants(10L, 30L));

        UsageAggregationResult result = service.aggregate(DAY);

        assertThat(result).isEqualTo(new UsageAggregationResult(DAY, 2, 1, false));
        assertThat(store.upserts).hasSize(1);
        assertThat(store.upserts.getFirst().date()).isEqualTo(DAY);
        assertThat(store.upserts.getFirst().rows()).containsExactlyInAnyOrder(
                new DailyUsageRow(1L, 10L, 20L, 3L),
                new DailyUsageRow(2L, 10L, 30L, 5L));
    }

    @Test
    @DisplayName("그날 호출이 하나도 없으면 DB를 건드리지 않는다 (0행을 만들지 않음)")
    void noCallsNoWrite() {
        UsageAggregationResult result = service.aggregate(DAY);

        assertThat(result).isEqualTo(new UsageAggregationResult(DAY, 0, 0, false));
        assertThat(store.lookups).isZero();
        assertThat(store.upserts).isEmpty();
    }

    @Test
    @DisplayName("모르는 키만 있으면 upsert를 부르지 않는다")
    void onlyUnknownKeys() {
        source.counts.put(999L, 7L);

        assertThat(service.aggregate(DAY)).isEqualTo(new UsageAggregationResult(DAY, 0, 1, false));
        assertThat(store.upserts).isEmpty();
    }

    @Test
    @DisplayName("TenantContext가 있으면 거부한다 (필터가 켜져 한 테넌트만 처리될 수 있음)")
    void rejectsTenantContext() {
        assertThatThrownBy(() -> TenantContext.callAs(1L, () -> service.aggregate(DAY)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(source.calls).isZero();
    }

    @Test
    @DisplayName("aggregateYesterday와 스케줄러는 rate-limit zone(KST) 기준 어제를 집계한다 (Clock은 UTC)")
    void yesterdayInRateLimitZone() {
        assertThat(service.aggregateYesterday().date()).isEqualTo(DAY);

        new UsageAggregationScheduler(service).aggregateYesterday();
        assertThat(source.dates).containsExactly(DAY, DAY);
    }

    static class FakeSource implements DailyCallCountSource {
        final Map<Long, Long> counts = new LinkedHashMap<>();
        final List<LocalDate> dates = new ArrayList<>();
        RuntimeException failure;
        int calls;

        @Override
        public Map<Long, Long> countsOf(LocalDate date) {
            calls++;
            dates.add(date);
            if (failure != null) {
                throw failure;
            }
            return new LinkedHashMap<>(counts);
        }
    }

    static class FakeStore implements UsageDailyStore {
        final Map<Long, KeyTenants> tenants = new HashMap<>();
        final List<Upsert> upserts = new ArrayList<>();
        RuntimeException upsertFailure;
        int lookups;

        @Override
        public Map<Long, KeyTenants> findKeyTenants(Collection<Long> apiKeyIds) {
            lookups++;
            Map<Long, KeyTenants> found = new HashMap<>();
            apiKeyIds.forEach(id -> {
                if (tenants.containsKey(id)) {
                    found.put(id, tenants.get(id));
                }
            });
            return found;
        }

        @Override
        public void upsert(LocalDate usageDate, List<DailyUsageRow> rows) {
            if (upsertFailure != null) {
                throw upsertFailure;
            }
            upserts.add(new Upsert(usageDate, List.copyOf(rows)));
        }

        record Upsert(LocalDate date, List<DailyUsageRow> rows) {
        }
    }
}
