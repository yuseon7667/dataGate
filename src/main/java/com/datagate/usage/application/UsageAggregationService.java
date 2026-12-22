package com.datagate.usage.application;

import com.datagate.common.tenant.TenantContext;
import com.datagate.openapi.application.RateLimitProperties;
import com.datagate.usage.application.UsageDailyStore.DailyUsageRow;
import com.datagate.usage.application.UsageDailyStore.KeyTenants;
import com.datagate.usage.domain.UsageDates;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Redis의 하루 사용량을 usage_daily로 옮긴다 (FR-10). 스케줄러가 매시 "어제"를 부른다.
 *
 * <p><b>멱등</b>: Redis 값으로 덮어쓰는 upsert라 같은 날을 몇 번 돌려도 결과가 같다. 그래서 하루 한 번이 아니라 매시 돌려
 * Redis 장애로 한 번 실패해도 다음 정각에 다시 시도하고(키는 빨라야 다음 날 24:00에 만료), 서버가 여러 대여도 결과가 같다.
 *
 * <p>Redis에 키가 없는 키(호출 없음, 또는 Redis 재시작으로 사라짐)는 건드리지 않는다 → 이미 저장한 값을 0으로 덮지 않는다.
 */
@Service
public class UsageAggregationService {

    private static final Logger log = LoggerFactory.getLogger(UsageAggregationService.class);

    private final DailyCallCountSource source;
    private final UsageDailyStore store;
    private final Clock clock;
    private final RateLimitProperties rateLimitProperties;

    public UsageAggregationService(DailyCallCountSource source, UsageDailyStore store,
                                   Clock clock, RateLimitProperties rateLimitProperties) {
        this.source = source;
        this.store = store;
        this.clock = clock;
        this.rateLimitProperties = rateLimitProperties;
    }

    /** FR-09 카운터와 같은 시간대({@code datagate.rate-limit.zone}) 기준 어제를 집계한다. */
    public UsageAggregationResult aggregateYesterday() {
        return aggregate(UsageDates.yesterday(clock, rateLimitProperties.zone()));
    }

    /**
     * {@code date}의 사용량을 집계한다.
     *
     * <p>Redis에 접근하지 못하면({@link DataAccessException}) WARN을 남기고 아무것도 쓰지 않는다 (다음 실행이 다시 시도).
     * DB 오류는 숨기지 않고 던진다. api_key에 없는 키 ID는 건너뛴다.
     *
     * @throws IllegalStateException TenantContext가 채워져 있음 (모든 테넌트 대상이라 필터가 꺼져 있어야 한다)
     */
    @Transactional
    public UsageAggregationResult aggregate(LocalDate date) {
        if (TenantContext.current().isPresent()) {
            throw new IllegalStateException("사용량 집계는 모든 테넌트 대상이라 TenantContext 없이 실행해야 합니다.");
        }

        Map<Long, Long> counts;
        try {
            counts = source.countsOf(date);
        } catch (DataAccessException e) {
            log.warn("사용량 집계 실패: Redis에 접근하지 못했습니다 (date={}, {}). 다음 실행에서 다시 시도합니다.",
                    date, e.getClass().getSimpleName());
            return UsageAggregationResult.sourceUnavailable(date);
        }
        if (counts.isEmpty()) {
            return new UsageAggregationResult(date, 0, 0, false);
        }

        Map<Long, KeyTenants> tenants = store.findKeyTenants(counts.keySet());
        List<DailyUsageRow> rows = new ArrayList<>(counts.size());
        List<Long> unknown = new ArrayList<>();
        counts.forEach((apiKeyId, callCount) -> {
            KeyTenants t = tenants.get(apiKeyId);
            if (t == null) {
                unknown.add(apiKeyId);
            } else {
                rows.add(new DailyUsageRow(apiKeyId, t.ownerTenantId(), t.applicantTenantId(), callCount));
            }
        });
        if (!unknown.isEmpty()) {
            log.warn("사용량 집계: api_key에 없는 키 {}개를 건너뜁니다 (date={}, ids={}).", unknown.size(), date, unknown);
        }
        if (!rows.isEmpty()) {
            store.upsert(date, rows);
        }
        return new UsageAggregationResult(date, rows.size(), unknown.size(), false);
    }
}
