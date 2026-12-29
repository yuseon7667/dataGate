package com.datagate.export.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class IdempotencyKeyTest {

    @Test
    @DisplayName("1자와 100자는 되고 101자는 안 된다")
    void lengthBoundary() {
        assertThat(new IdempotencyKey("a").value()).isEqualTo("a");
        assertThat(new IdempotencyKey("a".repeat(100)).value()).hasSize(100);
        assertThatIllegalArgumentException().isThrownBy(() -> new IdempotencyKey("a".repeat(101)));
    }

    @Test
    @DisplayName("UUID와 기호를 쓸 수 있다 (허용 범위 양끝 ! ~ 포함)")
    void allowedCharacters() {
        assertThat(new IdempotencyKey("3f2504e0-4f89-41d3-9a0c-0305e82c3301").value()).hasSize(36);
        assertThat(new IdempotencyKey("!~").value()).isEqualTo("!~");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", " ", "a b", "a ", "a\tb", "한글", "a\u007F"})
    @DisplayName("없음·공백·제어문자·한글은 안 된다")
    void rejected(String value) {
        assertThatIllegalArgumentException().isThrownBy(() -> new IdempotencyKey(value));
    }
}
