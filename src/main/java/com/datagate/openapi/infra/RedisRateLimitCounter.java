package com.datagate.openapi.infra;

import com.datagate.openapi.application.RateLimitCounter;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Redis 카운터 (FR-09). 키 {@code rate:{apiKeyId}:{yyyyMMdd}}, 값은 그날 허용된 호출 수.
 *
 * <p>왜 Lua 스크립트인가: "현재 값 확인 → INCR → 첫 호출이면 EXPIRE"를 Java에서 명령 여러 개로 보내면
 * 확인과 증가 사이에 다른 요청이 끼어들어 한도를 넘거나, INCR 뒤 EXPIRE 전에 앱이 죽으면 만료 없는 키가 남는다.
 * Redis는 스크립트 하나를 다른 명령 없이 끝까지 실행하므로 이 세 단계가 한 번에 일어난다
 * (학습 테스트 {@code RedisRateLimitLearningTest}에서 20개 동시 실행으로 확인).
 *
 * <p>하루의 경계는 키의 날짜가 정한다. TTL(48시간)은 청소용이며, FR-10 집계 배치가 전날 키를 읽을 수 있게 하루보다 길게 둔다.
 * <b>키 형식과 TTL은 FR-10과의 약속이다. 바꾸면 docs/handoff/rate-limit.md도 고친다.</b>
 */
@Component
public class RedisRateLimitCounter implements RateLimitCounter {

    static final Duration TTL = Duration.ofHours(48);
    private static final String KEY_PREFIX = "rate:";

    private static final DefaultRedisScript<Long> INCREMENT_IF_BELOW = new DefaultRedisScript<>("""
            local current = tonumber(redis.call('GET', KEYS[1]) or '0')
            if current >= tonumber(ARGV[1]) then
              return -1
            end
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
              redis.call('EXPIRE', KEYS[1], ARGV[2])
            end
            return count
            """, Long.class);

    private final StringRedisTemplate redis;

    public RedisRateLimitCounter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public static String key(long apiKeyId, LocalDate date) {
        return KEY_PREFIX + apiKeyId + ":" + date.format(DateTimeFormatter.BASIC_ISO_DATE);
    }

    @Override
    public long incrementIfBelow(long apiKeyId, LocalDate date, long limit) {
        Long result = redis.execute(INCREMENT_IF_BELOW, List.of(key(apiKeyId, date)),
                String.valueOf(limit), String.valueOf(TTL.toSeconds()));
        if (result == null) {
            throw new IllegalStateException("사용량 제한 스크립트가 값을 돌려주지 않았습니다.");
        }
        return result;
    }
}
