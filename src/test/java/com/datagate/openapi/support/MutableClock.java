package com.datagate.openapi.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

/**
 * 테스트가 시각을 옮길 수 있는 Clock. 저절로 흐르지 않는다 (테스트 도중 자정을 넘어 결과가 흔들리지 않게).
 * 통합 테스트에서 {@code @Primary} 빈으로 등록하면 JWT·API 키 만료·사용량 제한이 모두 이 시각을 쓴다.
 */
public class MutableClock extends Clock {

    private final ZoneId zone;
    private volatile Instant instant;

    public MutableClock(Instant instant, ZoneId zone) {
        this.instant = instant;
        this.zone = zone;
    }

    public void set(Instant instant) {
        this.instant = instant;
    }

    public void advance(Duration duration) {
        this.instant = instant.plus(duration);
    }

    @Override
    public Instant instant() {
        return instant;
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return new MutableClock(instant, zone);
    }
}
