package com.datagate.tenant.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TenantTest {

    @Test
    @DisplayName("테넌트를 만들면 상태는 ACTIVE이고 이름 앞뒤 공백은 제거된다")
    void createTenant() {
        Tenant tenant = new Tenant("  데이터게이트  ", TenantPlan.BASIC);

        assertThat(tenant.getName()).isEqualTo("데이터게이트");
        assertThat(tenant.getPlan()).isEqualTo(TenantPlan.BASIC);
        assertThat(tenant.getStatus()).isEqualTo(TenantStatus.ACTIVE);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    @DisplayName("이름이 비어 있으면 만들 수 없다")
    void nameRequired(String name) {
        assertThatThrownBy(() -> new Tenant(name, TenantPlan.FREE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("이름은 100자까지 허용한다")
    void nameMaxLength() {
        Tenant tenant = new Tenant("가".repeat(Tenant.NAME_MAX_LENGTH), TenantPlan.FREE);

        assertThat(tenant.getName()).hasSize(Tenant.NAME_MAX_LENGTH);
    }

    @Test
    @DisplayName("이름이 101자면 만들 수 없다")
    void nameTooLong() {
        assertThatThrownBy(() -> new Tenant("가".repeat(Tenant.NAME_MAX_LENGTH + 1), TenantPlan.FREE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("요금제가 없으면 만들 수 없다")
    void planRequired() {
        assertThatThrownBy(() -> new Tenant("데이터게이트", null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
