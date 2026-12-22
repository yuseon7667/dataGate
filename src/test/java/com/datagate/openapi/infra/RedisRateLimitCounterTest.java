package com.datagate.openapi.infra;

import com.datagate.TestcontainersConfiguration;
import com.datagate.openapi.application.RateLimitCounter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;

/** Redis 카운터 구현 (FR-09). 키 형식·TTL은 FR-10 집계와의 약속이라 테스트로 고정한다. */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class RedisRateLimitCounterTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 23);

    @Autowired
    RedisRateLimitCounter counter;

    @Autowired
    StringRedisTemplate redis;

    // 실제 키 ID와 겹치지 않게 큰 수
    private final long apiKeyId = 9_000_000_000L + ThreadLocalRandom.current().nextLong(1_000_000);

    @AfterEach
    void cleanUp() {
        redis.delete(redis.keys("rate:" + apiKeyId + ":*"));
    }

    @Test
    @DisplayName("키 형식은 rate:{apiKeyId}:{yyyyMMdd}")
    void keyFormat() {
        assertThat(RedisRateLimitCounter.key(42L, DAY)).isEqualTo("rate:42:20261223");
    }

    @Test
    @DisplayName("FR-10 읽기: keyPattern은 rate:*:{yyyyMMdd}, parseApiKeyId는 key()가 만든 키에서 ID를 되찾는다")
    void keyPatternAndParseRoundTrip() {
        assertThat(RedisRateLimitCounter.keyPattern(DAY)).isEqualTo("rate:*:20261223");
        assertThat(RedisRateLimitCounter.parseApiKeyId(RedisRateLimitCounter.key(42L, DAY), DAY)).hasValue(42L);
        assertThat(RedisRateLimitCounter.parseApiKeyId(RedisRateLimitCounter.key(Long.MAX_VALUE, DAY), DAY)).hasValue(Long.MAX_VALUE);
    }

    @Test
    @DisplayName("FR-10 읽기: MATCH의 *가 맞춘 다른 모양의 키·다른 날짜는 empty")
    void parseRejectsOtherShapes() {
        for (String key : new String[]{
                "rate:20261223", "rate::20261223", "rate:abc:20261223", "rate:1:2:20261223", "rate:-1:20261223",
                "rate:0:20261223", "rate:٣:20261223", "rate:99999999999999999999:20261223", "rate:1:20261222",
                "learn:1:20261223", "rate:1:20261223:x", null}) {
            assertThat(RedisRateLimitCounter.parseApiKeyId(key, DAY)).as(String.valueOf(key)).isEmpty();
        }
    }

    @Test
    @DisplayName("한도 3: 1, 2, 3 다음 REJECTED, 저장된 값은 3 (거부는 세지 않음)")
    void stopsAtLimit() {
        assertThat(counter.incrementIfBelow(apiKeyId, DAY, 3)).isEqualTo(1);
        assertThat(counter.incrementIfBelow(apiKeyId, DAY, 3)).isEqualTo(2);
        assertThat(counter.incrementIfBelow(apiKeyId, DAY, 3)).isEqualTo(3);
        assertThat(counter.incrementIfBelow(apiKeyId, DAY, 3)).isEqualTo(RateLimitCounter.REJECTED);

        assertThat(redis.opsForValue().get(RedisRateLimitCounter.key(apiKeyId, DAY))).isEqualTo("3");
    }

    @Test
    @DisplayName("첫 호출에 TTL 48시간이 걸린다 (FR-10 배치가 전날 키를 읽을 수 있게)")
    void ttl48Hours() {
        counter.incrementIfBelow(apiKeyId, DAY, 3);

        Long ttl = redis.getExpire(RedisRateLimitCounter.key(apiKeyId, DAY));
        assertThat(ttl).isBetween(RedisRateLimitCounter.TTL.toSeconds() - 5, RedisRateLimitCounter.TTL.toSeconds());
    }

    @Test
    @DisplayName("날짜가 다르면 다른 키라 따로 센다")
    void separateByDate() {
        for (int i = 0; i < 3; i++) {
            counter.incrementIfBelow(apiKeyId, DAY, 3);
        }

        assertThat(counter.incrementIfBelow(apiKeyId, DAY.plusDays(1), 3)).isEqualTo(1);
    }
}
