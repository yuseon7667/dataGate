package com.datagate.openapi.application;

import com.datagate.tenant.domain.TenantPlan;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.ZoneId;
import java.util.Map;

/**
 * 사용량 제한 설정 (datagate.rate-limit.*, FR-09).
 *
 * @param zone        하루의 경계를 정하는 시간대 (Asia/Seoul)
 * @param dailyLimits 요금제별 하루 호출 한도. 모든 요금제에 1 이상의 값이 있어야 앱이 뜬다
 */
@ConfigurationProperties(prefix = "datagate.rate-limit")
public record RateLimitProperties(ZoneId zone, Map<TenantPlan, Long> dailyLimits) {

    public RateLimitProperties {
        if (zone == null) {
            throw new IllegalStateException("datagate.rate-limit.zone은 필수입니다.");
        }
        if (dailyLimits == null) {
            throw new IllegalStateException("datagate.rate-limit.daily-limits는 필수입니다.");
        }
        for (TenantPlan plan : TenantPlan.values()) {
            Long limit = dailyLimits.get(plan);
            if (limit == null || limit < 1) {
                throw new IllegalStateException("datagate.rate-limit.daily-limits." + plan + "는 1 이상이어야 합니다.");
            }
        }
        dailyLimits = Map.copyOf(dailyLimits);
    }

    public long limitOf(TenantPlan plan) {
        return dailyLimits.get(plan);
    }
}
