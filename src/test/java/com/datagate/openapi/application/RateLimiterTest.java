package com.datagate.openapi.application;

import com.datagate.openapi.domain.OpenApiPrincipal;
import com.datagate.openapi.domain.RateLimitDecision;
import com.datagate.tenant.domain.TenantPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 판정 로직을 Redis 없이 확인한다. 카운터는 메모리 가짜, 시각은 Clock.fixed. */
class RateLimiterTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final RateLimitProperties PROPERTIES = new RateLimitProperties(SEOUL,
            Map.of(TenantPlan.FREE, 3L, TenantPlan.BASIC, 5L, TenantPlan.PRO, 100L));
    private static final OpenApiPrincipal FREE_KEY = new OpenApiPrincipal(1L, 10L, TenantPlan.FREE);
    private static final Instant NOON = ZonedDateTime.of(2026, 12, 23, 12, 0, 0, 0, SEOUL).toInstant();

    /** Lua 스크립트와 같은 규칙: 한도에 도달하면 올리지 않고 REJECTED. 받은 인자를 기록한다. */
    static class InMemoryCounter implements RateLimitCounter {
        final Map<String, Long> counts = new HashMap<>();
        final List<String> calls = new ArrayList<>();

        @Override
        public long incrementIfBelow(long apiKeyId, LocalDate date, long limit) {
            String key = apiKeyId + ":" + date;
            calls.add(key + ":" + limit);
            long current = counts.getOrDefault(key, 0L);
            if (current >= limit) {
                return REJECTED;
            }
            counts.put(key, current + 1);
            return current + 1;
        }
    }

    private static RateLimiter limiter(RateLimitCounter counter, Instant now) {
        return new RateLimiter(counter, PROPERTIES, Clock.fixed(now, ZoneId.of("UTC")));
    }

    @Test
    @DisplayName("한도 3: 1·2·3번째 허용(remaining 2·1·0), 4번째 거부")
    void boundary() {
        RateLimiter limiter = limiter(new InMemoryCounter(), NOON);

        assertThat(limiter.check(FREE_KEY)).get().extracting(RateLimitDecision::allowed, RateLimitDecision::remaining)
                .containsExactly(true, 2L);
        assertThat(limiter.check(FREE_KEY)).get().extracting(RateLimitDecision::remaining).isEqualTo(1L);
        RateLimitDecision third = limiter.check(FREE_KEY).orElseThrow();
        assertThat(third.allowed()).isTrue();
        assertThat(third.remaining()).isZero();

        RateLimitDecision fourth = limiter.check(FREE_KEY).orElseThrow();
        assertThat(fourth.allowed()).isFalse();
        assertThat(fourth.remaining()).isZero();
        assertThat(fourth.limit()).isEqualTo(3);
    }

    @Test
    @DisplayName("요금제별 한도를 카운터에 넘긴다 (BASIC 5)")
    void limitByPlan() {
        InMemoryCounter counter = new InMemoryCounter();

        RateLimitDecision decision = limiter(counter, NOON).check(new OpenApiPrincipal(2L, 10L, TenantPlan.BASIC)).orElseThrow();

        assertThat(decision.limit()).isEqualTo(5);
        assertThat(decision.remaining()).isEqualTo(4);
        assertThat(counter.calls).containsExactly("2:2026-12-23:5");
    }

    @Test
    @DisplayName("JVM·Clock 시간대와 상관없이 KST 날짜로 센다: UTC 15:00 = KST 다음 날")
    void countsByKstDate() {
        InMemoryCounter counter = new InMemoryCounter();

        limiter(counter, Instant.parse("2026-12-23T14:59:59Z")).check(FREE_KEY);
        limiter(counter, Instant.parse("2026-12-23T15:00:00Z")).check(FREE_KEY);

        assertThat(counter.calls).containsExactly("1:2026-12-23:3", "1:2026-12-24:3");
    }

    @Test
    @DisplayName("다음 날이 되면 다시 허용된다")
    void nextDayAllowedAgain() {
        InMemoryCounter counter = new InMemoryCounter();
        RateLimiter today = limiter(counter, NOON);
        for (int i = 0; i < 3; i++) {
            today.check(FREE_KEY);
        }
        assertThat(today.check(FREE_KEY)).get().extracting(RateLimitDecision::allowed).isEqualTo(false);

        RateLimitDecision tomorrow = limiter(counter, NOON.plusSeconds(86_400)).check(FREE_KEY).orElseThrow();

        assertThat(tomorrow.allowed()).isTrue();
        assertThat(tomorrow.remaining()).isEqualTo(2);
    }

    @Test
    @DisplayName("Reset은 다음 자정(KST) epoch 초, Retry-After는 자정까지 남은 초")
    void resetAndRetryAfter() {
        Instant oneSecondBeforeMidnight = ZonedDateTime.of(2026, 12, 23, 23, 59, 59, 0, SEOUL).toInstant();

        RateLimitDecision decision = limiter(new InMemoryCounter(), oneSecondBeforeMidnight).check(FREE_KEY).orElseThrow();

        assertThat(decision.resetEpochSeconds()).isEqualTo(Instant.parse("2026-12-23T15:00:00Z").getEpochSecond());
        assertThat(decision.retryAfterSeconds()).isEqualTo(1);
    }

    @Test
    @DisplayName("카운터가 Redis 연결 실패를 던지면 비어 있음(fail-open)을 돌려준다")
    void failOpenOnRedisFailure() {
        RateLimitCounter down = (apiKeyId, date, limit) -> {
            throw new RedisConnectionFailureException("down");
        };

        assertThat(limiter(down, NOON).check(FREE_KEY)).isEmpty();
    }

    @Test
    @DisplayName("DataAccessException이 아닌 예외는 삼키지 않는다 (버그를 장애로 숨기지 않음)")
    void otherExceptionsPropagate() {
        RateLimitCounter broken = (apiKeyId, date, limit) -> {
            throw new IllegalStateException("bug");
        };

        assertThatThrownBy(() -> limiter(broken, NOON).check(FREE_KEY)).isInstanceOf(IllegalStateException.class);
    }
}
