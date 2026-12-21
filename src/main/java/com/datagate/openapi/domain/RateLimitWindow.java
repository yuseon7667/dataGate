package com.datagate.openapi.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 사용량 제한의 하루 창 (FR-09). 고정 창: 지정한 시간대(기본 Asia/Seoul)의 자정부터 다음 자정 전까지가 하루다.
 *
 * <p>JVM 시간대와 상관없이 같은 시각은 같은 날짜가 된다. EC2 컨테이너가 UTC여도 한국 자정에 한도가 바뀐다.
 *
 * @param date    이 창의 날짜 (카운터 키에 들어간다)
 * @param resetAt 다음 창이 시작하는 시각 (다음 날 자정)
 */
public record RateLimitWindow(LocalDate date, Instant resetAt) {

    public static RateLimitWindow of(Instant now, ZoneId zone) {
        LocalDate date = now.atZone(zone).toLocalDate();
        Instant resetAt = date.plusDays(1).atStartOfDay(zone).toInstant();
        return new RateLimitWindow(date, resetAt);
    }

    /** 다음 창까지 남은 초 (올림). 23:59:59.000이면 1, 00:00:00이면 86400. */
    public long secondsUntilReset(Instant now) {
        Duration left = Duration.between(now, resetAt);
        long seconds = left.getSeconds();
        return left.getNano() > 0 ? seconds + 1 : seconds;
    }
}
