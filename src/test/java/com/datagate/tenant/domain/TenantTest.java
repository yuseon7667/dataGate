package com.datagate.tenant.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TenantTest {

    private static final String CODE = "datagate";

    @Test
    @DisplayName("테넌트를 만들면 상태는 ACTIVE이고 이름 앞뒤 공백은 제거된다")
    void createTenant() {
        Tenant tenant = new Tenant("  데이터게이트  ", CODE, TenantPlan.BASIC);

        assertThat(tenant.getName()).isEqualTo("데이터게이트");
        assertThat(tenant.getCode()).isEqualTo(CODE);
        assertThat(tenant.getPlan()).isEqualTo(TenantPlan.BASIC);
        assertThat(tenant.getStatus()).isEqualTo(TenantStatus.ACTIVE);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    @DisplayName("이름이 비어 있으면 만들 수 없다")
    void nameRequired(String name) {
        assertThatThrownBy(() -> new Tenant(name, CODE, TenantPlan.FREE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("이름은 100자까지 허용한다")
    void nameMaxLength() {
        Tenant tenant = new Tenant("가".repeat(Tenant.NAME_MAX_LENGTH), CODE, TenantPlan.FREE);

        assertThat(tenant.getName()).hasSize(Tenant.NAME_MAX_LENGTH);
    }

    @Test
    @DisplayName("이름이 101자면 만들 수 없다")
    void nameTooLong() {
        assertThatThrownBy(() -> new Tenant("가".repeat(Tenant.NAME_MAX_LENGTH + 1), CODE, TenantPlan.FREE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("요금제가 없으면 만들 수 없다")
    void planRequired() {
        assertThatThrownBy(() -> new Tenant("데이터게이트", CODE, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("code는 앞뒤 공백을 없애고 소문자로 저장한다")
    void codeIsNormalized() {
        Tenant tenant = new Tenant("데이터게이트", "  Data-Gate ", TenantPlan.FREE);

        assertThat(tenant.getCode()).isEqualTo("data-gate");
    }

    @Test
    @DisplayName("code는 3자와 30자를 허용한다")
    void codeLengthBoundaryAllowed() {
        assertThat(Tenant.normalizeCode("a1b")).hasSize(Tenant.CODE_MIN_LENGTH);
        assertThat(Tenant.normalizeCode("a".repeat(Tenant.CODE_MAX_LENGTH))).hasSize(Tenant.CODE_MAX_LENGTH);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "ab",   // 2자
            "data_gate", "data.gate", "데이터", "data gate",
            "-acme", "acme-"
    })
    @DisplayName("code가 2자이거나 허용 안 된 문자, 하이픈 시작·끝이면 거부한다")
    void codeInvalid(String code) {
        assertThatThrownBy(() -> new Tenant("데이터게이트", code, TenantPlan.FREE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("code가 31자면 거부한다")
    void codeTooLong() {
        assertThatThrownBy(() -> Tenant.normalizeCode("a".repeat(Tenant.CODE_MAX_LENGTH + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    @DisplayName("code가 비어 있으면 만들 수 없다")
    void codeRequired(String code) {
        assertThatThrownBy(() -> new Tenant("데이터게이트", code, TenantPlan.FREE))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
