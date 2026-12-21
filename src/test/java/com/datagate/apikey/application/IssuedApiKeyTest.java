package com.datagate.apikey.application;

import com.datagate.apiapplication.api.dto.IssuedApiKeyResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class IssuedApiKeyTest {

    private static final String RAW = "dg_abcd1234_SECRETsecretSECRETsecretSECRETsecret0123";

    @Test
    @DisplayName("발급 결과와 발급 응답의 toString에 원문이 나오지 않는다 (로그 노출 방지)")
    void toStringHidesRaw() {
        IssuedApiKey issued = new IssuedApiKey(1L, 2L, RAW, "dg_abcd1234", LocalDateTime.of(2027, 1, 20, 10, 0));

        assertThat(issued.toString()).doesNotContain(RAW).contains("dg_abcd1234");
        assertThat(IssuedApiKeyResponse.from(issued).toString()).doesNotContain(RAW).contains("dg_abcd1234");
        // 직렬화에 쓰는 접근자는 원문을 그대로 준다 (응답 본문에는 나가야 한다)
        assertThat(IssuedApiKeyResponse.from(issued).apiKey()).isEqualTo(RAW);
    }
}
