package com.datagate.dataset.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class ColumnTypeInferrerTest {

    private static ColumnDataType infer(String... values) {
        ColumnTypeInferrer inferrer = new ColumnTypeInferrer();
        Arrays.stream(values).forEach(inferrer::accept);
        return inferrer.result();
    }

    @ParameterizedTest(name = "[{0}] → {1}")
    @CsvSource(delimiter = '|', value = {
            "true,FALSE,True                         | BOOLEAN",
            "1,-20,+3,0                              | INTEGER",
            "9223372036854775807                     | INTEGER",
            "9223372036854775808                     | DECIMAL",
            "1,2.5,-0.75                             | DECIMAL",
            "2026-12-17,2024-02-29                   | DATE",
            "2026-12-17 09:30:00,2026-12-17T23:59:59 | DATETIME",
            "abc,1                                   | STRING",
    })
    @DisplayName("모든 값에 맞는 타입 중 우선순위가 가장 높은 것을 고른다")
    void infersType(String values, ColumnDataType expected) {
        assertThat(infer(values.split(","))).isEqualTo(expected);
    }

    /** 값 구분자는 ';' (천 단위 쉼표 케이스 때문에 ','를 쓰지 않는다) */
    @ParameterizedTest(name = "{2}")
    @CsvSource(delimiter = '|', value = {
            "Y;N                            | STRING  | Y/N은 BOOLEAN이 아니다",
            "0;1                            | INTEGER | 0/1은 BOOLEAN이 아니라 INTEGER",
            "007;010                        | STRING  | 0으로 시작하는 코드는 숫자가 아니다",
            "1e5                            | STRING  | 지수 표기는 숫자가 아니다",
            "'1,000'                        | STRING  | 천 단위 쉼표는 숫자가 아니다",
            ".5                             | STRING  | 정수부 없는 소수는 숫자가 아니다",
            "2024-02-30                     | STRING  | 없는 날짜는 DATE가 아니다",
            "20261217                       | INTEGER | yyyyMMdd는 날짜가 아니라 INTEGER",
            "2026/12/17                     | STRING  | 슬래시 날짜는 DATE가 아니다",
            "2026-12-17 24:00:00            | STRING  | 없는 시각은 DATETIME이 아니다",
            "2026-12-17 09:30               | STRING  | 초가 없으면 DATETIME이 아니다",
            "2026-12-17;2026-12-17 09:30:00 | STRING  | DATE와 DATETIME이 섞이면 STRING",
    })
    @DisplayName("경계·실패 케이스")
    void edgeCases(String values, ColumnDataType expected, String description) {
        assertThat(infer(values.split(";"))).as(description).isEqualTo(expected);
    }

    @Test
    @DisplayName("빈 값과 공백만 있는 값은 판단에서 빼고, 값 앞뒤 공백은 무시한다")
    void blanksIgnored() {
        assertThat(infer("", " 12 ", null, "   ", "3")).isEqualTo(ColumnDataType.INTEGER);
    }

    @Test
    @DisplayName("값이 하나도 없거나 모두 비어 있으면 STRING")
    void allBlank() {
        assertThat(infer()).isEqualTo(ColumnDataType.STRING);
        assertThat(infer("", " ")).isEqualTo(ColumnDataType.STRING);
    }

    @Test
    @DisplayName("STRING으로 확정된 뒤에는 숫자가 와도 STRING이다")
    void stringIsFinal() {
        assertThat(infer("1", "x", "2", "3")).isEqualTo(ColumnDataType.STRING);
    }
}
