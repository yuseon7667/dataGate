package com.datagate.member.domain;

import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MemberTest {

    private static final String HASH = "$2a$10$abcdefghijklmnopqrstuv";

    private final Tenant tenant = new Tenant("데이터게이트", "datagate", TenantPlan.FREE);

    @Test
    @DisplayName("회원을 만들면 상태는 ACTIVE이고 테넌트에 소속된다")
    void createMember() {
        Member member = new Member(tenant, "owner@datagate.com", HASH, MemberRole.OWNER);

        assertThat(member.getTenant()).isSameAs(tenant);
        assertThat(member.getRole()).isEqualTo(MemberRole.OWNER);
        assertThat(member.getStatus()).isEqualTo(MemberStatus.ACTIVE);
        assertThat(member.getPasswordHash()).isEqualTo(HASH);
    }

    @Test
    @DisplayName("이메일은 앞뒤 공백을 없애고 소문자로 저장한다")
    void emailIsNormalized() {
        Member member = new Member(tenant, "  Owner@DataGate.COM ", HASH, MemberRole.OWNER);

        assertThat(member.getEmail()).isEqualTo("owner@datagate.com");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    @DisplayName("이메일이 비어 있으면 만들 수 없다")
    void emailRequired(String email) {
        assertThatThrownBy(() -> new Member(tenant, email, HASH, MemberRole.VIEWER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("이메일은 255자까지 허용하고 256자는 거부한다")
    void emailMaxLength() {
        String local255 = "a".repeat(Member.EMAIL_MAX_LENGTH - "@d.io".length()) + "@d.io";
        String local256 = "a" + local255;

        assertThat(new Member(tenant, local255, HASH, MemberRole.VIEWER).getEmail()).hasSize(255);
        assertThatThrownBy(() -> new Member(tenant, local256, HASH, MemberRole.VIEWER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("테넌트 없이는 회원을 만들 수 없다")
    void tenantRequired() {
        assertThatThrownBy(() -> new Member(null, "a@d.io", HASH, MemberRole.VIEWER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @DisplayName("비밀번호 해시가 비어 있으면 만들 수 없다")
    void passwordHashRequired(String passwordHash) {
        assertThatThrownBy(() -> new Member(tenant, "a@d.io", passwordHash, MemberRole.VIEWER))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("권한이 없으면 만들 수 없다")
    void roleRequired() {
        assertThatThrownBy(() -> new Member(tenant, "a@d.io", HASH, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
