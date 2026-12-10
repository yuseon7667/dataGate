package com.datagate.member.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;

class MemberRoleTest {

    @ParameterizedTest(name = "{0}이 {1}을 부여 → {2}")
    @CsvSource({
            "OWNER,  OWNER,  false",
            "OWNER,  ADMIN,  true",
            "OWNER,  VIEWER, true",
            "ADMIN,  OWNER,  false",
            "ADMIN,  ADMIN,  false",
            "ADMIN,  VIEWER, true",
            "VIEWER, OWNER,  false",
            "VIEWER, ADMIN,  false",
            "VIEWER, VIEWER, false"
    })
    @DisplayName("역할별로 부여할 수 있는 역할 (3x3 전체)")
    void canGrant(MemberRole actor, MemberRole target, boolean expected) {
        assertThat(actor.canGrant(target)).isEqualTo(expected);
    }

    @ParameterizedTest
    @EnumSource(MemberRole.class)
    @DisplayName("부여할 역할이 없으면(null) 거부한다")
    void canGrantNull(MemberRole actor) {
        assertThat(actor.canGrant(null)).isFalse();
    }

    @Test
    @DisplayName("회원을 추가할 수 있는 역할은 OWNER와 ADMIN뿐이다")
    void canManageMembers() {
        assertThat(MemberRole.OWNER.canManageMembers()).isTrue();
        assertThat(MemberRole.ADMIN.canManageMembers()).isTrue();
        assertThat(MemberRole.VIEWER.canManageMembers()).isFalse();
    }
}
