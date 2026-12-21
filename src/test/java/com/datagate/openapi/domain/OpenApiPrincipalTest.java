package com.datagate.openapi.domain;

import com.datagate.tenant.domain.TenantPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OpenApiPrincipalTest {

    @Test
    @DisplayName("키의 데이터셋만 조회할 수 있다")
    void canAccessOnlyOwnDataset() {
        OpenApiPrincipal principal = new OpenApiPrincipal(1L, 10L, TenantPlan.FREE);

        assertThat(principal.canAccess(10L)).isTrue();
        assertThat(principal.canAccess(11L)).isFalse();
        assertThat(principal.canAccess(9L)).isFalse();
    }
}
