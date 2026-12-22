package com.datagate.openapi.application;

import com.datagate.tenant.domain.TenantPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RateLimitPropertiesTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Test
    @DisplayName("모든 요금제에 1 이상의 한도가 있으면 만들어지고 요금제별 한도를 돌려준다")
    void valid() {
        RateLimitProperties properties = new RateLimitProperties(SEOUL,
                Map.of(TenantPlan.FREE, 1L, TenantPlan.BASIC, 10L, TenantPlan.PRO, 100L));

        assertThat(properties.limitOf(TenantPlan.FREE)).isEqualTo(1);
        assertThat(properties.limitOf(TenantPlan.PRO)).isEqualTo(100);
    }

    @Test
    @DisplayName("요금제 하나라도 빠지면 앱이 뜨지 않는다")
    void missingPlan() {
        assertThatThrownBy(() -> new RateLimitProperties(SEOUL, Map.of(TenantPlan.FREE, 1L, TenantPlan.BASIC, 10L)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PRO");
    }

    @Test
    @DisplayName("한도 0은 거부한다 (경계: 1은 허용)")
    void zeroLimit() {
        assertThatThrownBy(() -> new RateLimitProperties(SEOUL,
                Map.of(TenantPlan.FREE, 0L, TenantPlan.BASIC, 10L, TenantPlan.PRO, 100L)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("FREE");
    }

    @Test
    @DisplayName("시간대나 한도 목록이 없으면 앱이 뜨지 않는다")
    void missingValues() {
        assertThatThrownBy(() -> new RateLimitProperties(null, Map.of()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new RateLimitProperties(SEOUL, null))
                .isInstanceOf(IllegalStateException.class);
    }
}
