package com.datagate.openapi.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RowCursorTest {

    private static String b64(String plain) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(plain.getBytes(StandardCharsets.US_ASCII));
    }

    @Test
    @DisplayName("인코딩한 것을 디코딩하면 같은 버전·행 번호, URL에 그대로 쓸 수 있는 문자만")
    void roundTrip() {
        RowCursor cursor = new RowCursor(3, 100_000L);

        String encoded = cursor.encode();

        assertThat(encoded).matches("[A-Za-z0-9_-]+");
        assertThat(RowCursor.decode(encoded)).isEqualTo(cursor);
    }

    @Test
    @DisplayName("행 번호·버전 최솟값 1, 큰 값도 왕복")
    void bounds() {
        assertThat(RowCursor.decode(new RowCursor(1, 1).encode())).isEqualTo(new RowCursor(1, 1));
        assertThat(RowCursor.decode(b64("v999999999:999999999999999999")))
                .isEqualTo(new RowCursor(999_999_999, 999_999_999_999_999_999L));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"not-base64!", "dj"})
    @DisplayName("Base64가 아니거나 비어 있으면 400용 IllegalArgumentException")
    void notBase64(String encoded) {
        assertThatThrownBy(() -> RowCursor.decode(encoded)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"abc", "v1", "v1:", ":5", "v0:5", "v1:0", "v-1:5", "v1:-5", "v1:5:6", " v1:5", "v1:5 ",
            "v1234567890:5", "v1:1234567890123456789"})
    @DisplayName("형식이 틀리거나 0·음수·자릿수 초과면 거부")
    void badFormat(String plain) {
        assertThatThrownBy(() -> RowCursor.decode(b64(plain)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(RowCursor.INVALID_MESSAGE);
    }

    @Test
    @DisplayName("64자를 넘으면 디코딩하지 않고 거부")
    void tooLong() {
        assertThatThrownBy(() -> RowCursor.decode("A".repeat(RowCursor.MAX_ENCODED_LENGTH + 1)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("생성할 때도 버전·행 번호는 1 이상")
    void constructorValidates() {
        assertThatThrownBy(() -> new RowCursor(0, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RowCursor(1, 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
