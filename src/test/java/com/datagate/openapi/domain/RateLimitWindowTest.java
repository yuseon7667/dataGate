package com.datagate.openapi.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitWindowTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private static Instant seoul(int year, int month, int day, int hour, int minute, int second, int nano) {
        return ZonedDateTime.of(year, month, day, hour, minute, second, nano, SEOUL).toInstant();
    }

    @Test
    @DisplayName("23:59:59.999 KST까지는 그날, 00:00:00 KST부터 다음 날 창이다")
    void dayBoundary() {
        RateLimitWindow lastMoment = RateLimitWindow.of(seoul(2026, 12, 23, 23, 59, 59, 999_000_000), SEOUL);
        RateLimitWindow midnight = RateLimitWindow.of(seoul(2026, 12, 24, 0, 0, 0, 0), SEOUL);

        assertThat(lastMoment.date()).isEqualTo(LocalDate.of(2026, 12, 23));
        assertThat(midnight.date()).isEqualTo(LocalDate.of(2026, 12, 24));
    }

    @Test
    @DisplayName("날짜는 JVM 시간대가 아니라 지정한 시간대 기준: UTC 12/23 15:00은 KST 12/24 00:00")
    void zoneDecidesDate() {
        Instant utcAfternoon = Instant.parse("2026-12-23T15:00:00Z");

        assertThat(RateLimitWindow.of(utcAfternoon, SEOUL).date()).isEqualTo(LocalDate.of(2026, 12, 24));
        assertThat(RateLimitWindow.of(utcAfternoon, ZoneId.of("UTC")).date()).isEqualTo(LocalDate.of(2026, 12, 23));
    }

    @Test
    @DisplayName("resetAt은 다음 날 00:00 KST")
    void resetAtNextMidnight() {
        RateLimitWindow window = RateLimitWindow.of(seoul(2026, 12, 23, 9, 30, 0, 0), SEOUL);

        assertThat(window.resetAt()).isEqualTo(seoul(2026, 12, 24, 0, 0, 0, 0));
        assertThat(window.resetAt()).isEqualTo(Instant.parse("2026-12-23T15:00:00Z"));
    }

    @Test
    @DisplayName("남은 초는 올림: 23:59:59.000 → 1, 23:59:59.999 → 1, 00:00:00 → 86400, 23:59:58.5 → 2")
    void secondsUntilReset() {
        Instant oneSecondLeft = seoul(2026, 12, 23, 23, 59, 59, 0);
        Instant almostMidnight = seoul(2026, 12, 23, 23, 59, 59, 999_000_000);
        Instant midnight = seoul(2026, 12, 24, 0, 0, 0, 0);
        Instant halfSecond = seoul(2026, 12, 23, 23, 59, 58, 500_000_000);

        assertThat(RateLimitWindow.of(oneSecondLeft, SEOUL).secondsUntilReset(oneSecondLeft)).isEqualTo(1);
        assertThat(RateLimitWindow.of(almostMidnight, SEOUL).secondsUntilReset(almostMidnight)).isEqualTo(1);
        assertThat(RateLimitWindow.of(midnight, SEOUL).secondsUntilReset(midnight)).isEqualTo(86_400);
        assertThat(RateLimitWindow.of(halfSecond, SEOUL).secondsUntilReset(halfSecond)).isEqualTo(2);
    }

    @Test
    @DisplayName("allowed의 remaining은 한도 - 사용 수, rejected는 0")
    void decisionRemaining() {
        assertThat(RateLimitDecision.allowed(3, 1, 0, 0).remaining()).isEqualTo(2);
        assertThat(RateLimitDecision.allowed(3, 3, 0, 0).remaining()).isZero();
        assertThat(RateLimitDecision.rejected(3, 0, 0).remaining()).isZero();
        assertThat(RateLimitDecision.rejected(3, 0, 0).allowed()).isFalse();
    }
}
