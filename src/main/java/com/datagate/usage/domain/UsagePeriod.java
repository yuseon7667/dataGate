package com.datagate.usage.domain;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/**
 * 사용량 조회 기간 (FR-10). from·to 모두 포함, 최대 {@value #MAX_DAYS}일.
 * 잘못된 값은 {@link IllegalArgumentException} → 400 {@code INVALID_INPUT}.
 */
public record UsagePeriod(LocalDate from, LocalDate to) {

    public static final int MAX_DAYS = 31;

    public UsagePeriod {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("from은 to보다 늦을 수 없습니다.");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new IllegalArgumentException("조회 기간은 최대 " + MAX_DAYS + "일입니다.");
        }
    }

    /**
     * 쿼리 파라미터를 해석한다. 둘 다 필수, 형식 yyyy-MM-dd (없는 날짜 2026-02-30 등은 거부).
     * 파라미터를 문자열로 받아 여기서 검증하는 이유: 스프링 바인딩 실패(타입 불일치·누락)는 공통 예외 처리에 없어 응답 형식이 달라진다.
     */
    public static UsagePeriod parse(String from, String to) {
        return new UsagePeriod(parseDate("from", from), parseDate("to", to));
    }

    private static LocalDate parseDate(String name, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + "는 필수입니다 (yyyy-MM-dd).");
        }
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(name + " 형식이 올바르지 않습니다 (yyyy-MM-dd).");
        }
    }
}
