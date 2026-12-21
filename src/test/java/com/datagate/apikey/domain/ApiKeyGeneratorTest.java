package com.datagate.apikey.domain;

import com.datagate.apikey.domain.ApiKeyGenerator.GeneratedApiKey;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ApiKeyGeneratorTest {

    private final ApiKeyGenerator generator = new ApiKeyGenerator();

    @Test
    @DisplayName("형식: dg_ + 식별 8자(소문자·숫자) + _ + 비밀 43자(Base64URL). prefix는 dg_ + 식별 8자")
    void format() {
        GeneratedApiKey key = generator.generate();

        assertThat(key.raw()).matches("dg_[a-z0-9]{8}_[A-Za-z0-9_-]{43}");
        assertThat(key.prefix()).matches("dg_[a-z0-9]{8}").hasSizeLessThanOrEqualTo(20); // prefix 컬럼 VARCHAR(20)
        assertThat(key.raw()).startsWith(key.prefix() + "_");
    }

    @Test
    @DisplayName("해시는 원문 전체의 SHA-256 소문자 hex 64자이고 원문과 다르다")
    void hashIsSha256OfRaw() throws Exception {
        GeneratedApiKey key = generator.generate();
        String expected = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(key.raw().getBytes(StandardCharsets.UTF_8)));

        assertThat(key.hash()).isEqualTo(expected).matches("[0-9a-f]{64}").isNotEqualTo(key.raw());
        assertThat(key.hash()).doesNotContain(key.raw());
    }

    @Test
    @DisplayName("같은 원문은 항상 같은 해시 (FR-08 인증에서 해시로 찾을 수 있다), 한 글자만 달라도 다른 해시")
    void hashIsDeterministic() {
        assertThat(ApiKeyGenerator.hash("dg_abc")).isEqualTo(ApiKeyGenerator.hash("dg_abc"));
        assertThat(ApiKeyGenerator.hash("dg_abc")).isNotEqualTo(ApiKeyGenerator.hash("dg_abd"));
    }

    @Test
    @DisplayName("1000개를 만들어도 원문·prefix·해시가 겹치지 않는다")
    void unique() {
        Set<String> raws = new HashSet<>();
        Set<String> hashes = new HashSet<>();
        Set<String> prefixes = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            GeneratedApiKey key = generator.generate();
            raws.add(key.raw());
            hashes.add(key.hash());
            prefixes.add(key.prefix());
        }
        assertThat(raws).hasSize(1000);
        assertThat(hashes).hasSize(1000);
        assertThat(prefixes).hasSize(1000); // 36^8 ≈ 2.8조 가지라 1000개에서 겹칠 확률은 무시할 수준
    }

    @Test
    @DisplayName("toString에 원문이 나오지 않는다 (로그 노출 방지)")
    void toStringHidesRaw() {
        GeneratedApiKey key = generator.generate();

        assertThat(key.toString()).doesNotContain(key.raw()).doesNotContain(key.hash()).contains(key.prefix());
    }
}
