package com.datagate.usage.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UsagePeriodTest {

    @Test
    @DisplayName("최대 31일: 12/01~12/31(31일)은 허용, 12/01~2027-01-01(32일)은 거부")
    void maxDaysBoundary() {
        UsagePeriod ok = UsagePeriod.parse("2026-12-01", "2026-12-31");
        assertThat(ok.from()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(ok.to()).isEqualTo(LocalDate.of(2026, 12, 31));

        assertThatThrownBy(() -> UsagePeriod.parse("2026-12-01", "2027-01-01"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("31");
    }

    @Test
    @DisplayName("from = to(하루)는 허용, from > to는 거부")
    void order() {
        assertThat(UsagePeriod.parse("2026-12-21", "2026-12-21").from()).isEqualTo(LocalDate.of(2026, 12, 21));

        assertThatThrownBy(() -> UsagePeriod.parse("2026-12-22", "2026-12-21"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest(name = "from={0}, to={1}")
    @CsvSource(value = {
            "NULL, 2026-12-21",
            "2026-12-21, NULL",
            "'', 2026-12-21",
            "'  ', 2026-12-21",
            "2026/12/21, 2026-12-21",
            "20261221, 2026-12-21",
            "2026-12-21T00:00, 2026-12-21",
            "2026-02-30, 2026-03-01",
            "2026-1-5, 2026-01-06",
    }, nullValues = "NULL")
    @DisplayName("누락·빈 값·형식 오류·없는 날짜는 IllegalArgumentException (→ 400)")
    void invalidInput(String from, String to) {
        assertThatThrownBy(() -> UsagePeriod.parse(from, to)).isInstanceOf(IllegalArgumentException.class);
    }
}
