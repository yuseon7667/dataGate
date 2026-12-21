package com.datagate.apikey.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApiKeyTest {

    private static final LocalDateTime ISSUED = LocalDateTime.of(2026, 12, 21, 10, 0, 0);
    private static final LocalDateTime EXPIRES = ISSUED.plusDays(30);

    private ApiKey newKey() {
        return new ApiKey(1L, 10L, 20L, "a".repeat(64), "dg_abcd1234", ISSUED);
    }

    @Test
    @DisplayName("발급하면 ACTIVE, 만료 = 발급 + 30일, 발급 시각이 created_at")
    void issued() {
        ApiKey key = newKey();

        assertThat(key.getStatus()).isEqualTo(ApiKeyStatus.ACTIVE);
        assertThat(key.getExpiresAt()).isEqualTo(EXPIRES);
        assertThat(key.getCreatedAt()).isEqualTo(ISSUED);
        assertThat(key.getRevokedAt()).isNull();
    }

    @Test
    @DisplayName("만료 경계: 1초 전까지 사용 가능, 정각부터 만료, 1초 후 만료")
    void usableBoundary() {
        ApiKey key = newKey();

        assertThat(key.isUsable(ISSUED)).isTrue();
        assertThat(key.isUsable(EXPIRES.minusSeconds(1))).isTrue();
        assertThat(key.isUsable(EXPIRES)).isFalse();
        assertThat(key.isUsable(EXPIRES.plusSeconds(1))).isFalse();
    }

    @Test
    @DisplayName("필수 값이 없으면 만들 수 없다")
    void requiresValues() {
        assertThatThrownBy(() -> new ApiKey(null, 10L, 20L, "h", "p", ISSUED)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ApiKey(1L, 10L, 20L, null, "p", ISSUED)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ApiKey(1L, 10L, 20L, "h", "p", null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    @DisplayName("toString에 해시를 넣지 않는다")
    void toStringHidesHash() {
        assertThat(newKey().toString()).doesNotContain("a".repeat(64)).contains("dg_abcd1234");
    }
}
