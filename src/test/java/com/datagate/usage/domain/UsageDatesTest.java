package com.datagate.usage.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class UsageDatesTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private static LocalDate yesterdayAt(String instant) {
        // Clock의 시간대는 UTC로 둔다 (서버가 UTC여도 KST로 계산하는지 본다)
        return UsageDates.yesterday(Clock.fixed(Instant.parse(instant), ZoneOffset.UTC), SEOUL);
    }

    @Test
    @DisplayName("KST 자정 경계: 12/23 00:00:00 KST → 어제 12/22, 12/22 23:59:59.999 KST → 어제 12/21")
    void kstMidnightBoundary() {
        assertThat(yesterdayAt("2026-12-22T15:00:00Z")).isEqualTo(LocalDate.of(2026, 12, 22));   // = 12/23 00:00 KST
        assertThat(yesterdayAt("2026-12-22T14:59:59.999Z")).isEqualTo(LocalDate.of(2026, 12, 21)); // = 12/22 23:59:59.999 KST
    }

    @Test
    @DisplayName("UTC로는 아직 12/22 09:00 이전이어도 KST가 12/23이면 어제는 12/22 (Clock 시간대를 쓰지 않음)")
    void ignoresClockZone() {
        // UTC 12/22 16:00 = KST 12/23 01:00. Clock 시간대(UTC)로 계산하면 12/21이 된다
        assertThat(yesterdayAt("2026-12-22T16:00:00Z")).isEqualTo(LocalDate.of(2026, 12, 22));
    }

    @Test
    @DisplayName("월·연 경계: 2027-01-01 00:10 KST → 어제 2026-12-31")
    void yearBoundary() {
        assertThat(yesterdayAt("2026-12-31T15:10:00Z")).isEqualTo(LocalDate.of(2026, 12, 31));
    }
}
