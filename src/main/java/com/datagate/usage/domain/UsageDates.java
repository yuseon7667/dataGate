package com.datagate.usage.domain;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;

/** 집계할 날짜 계산 (FR-10). */
public final class UsageDates {

    private UsageDates() {
    }

    /**
     * {@code zone} 기준 어제. FR-09 카운터가 같은 시간대({@code datagate.rate-limit.zone})로 키의 날짜를 정하므로 반드시 같은 zone을 넘긴다.
     * {@code Clock}의 시간대(JVM 기본)를 쓰면 서버가 UTC일 때 KST 00:00~09:00 사이에 그저께를 집계한다.
     */
    public static LocalDate yesterday(Clock clock, ZoneId zone) {
        return LocalDate.now(clock.withZone(zone)).minusDays(1);
    }
}
