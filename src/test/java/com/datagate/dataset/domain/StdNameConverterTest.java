package com.datagate.dataset.domain;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Collections;
import java.util.List;

import static com.datagate.dataset.domain.ColumnDataType.DATE;
import static com.datagate.dataset.domain.ColumnDataType.DATETIME;
import static com.datagate.dataset.domain.ColumnDataType.INTEGER;
import static com.datagate.dataset.domain.ColumnDataType.STRING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StdNameConverterTest {

    private static String one(String header, ColumnDataType type) {
        return StdNameConverter.convert(List.of(header), List.of(type)).getFirst();
    }

    @ParameterizedTest(name = "[{0}] {1} → {2}")
    @CsvSource(delimiter = '|', value = {
            // 어간
            "Station ID        | STRING   | station_id",
            "  rack-count!!    | INTEGER  | rack_count",
            "대여소             | STRING   | col_1",
            "2nd value         | STRING   | col_2nd_value",
            // _cd
            "station_code      | STRING   | station_cd",
            "StationCode       | STRING   | stationcode_cd",
            "region_cd         | STRING   | region_cd",
            "지역코드           | STRING   | col_1_cd",
            "code              | STRING   | code_cd",
            // _nm
            "station_name      | STRING   | station_nm",
            "기관명             | STRING   | col_1_nm",
            "station이름        | STRING   | station_nm",
            "name              | STRING   | name_nm",
            // _dt: 타입이 날짜면 이름보다 우선
            "created_date      | DATE     | created_dt",
            "updated_datetime  | DATETIME | updated_dt",
            "reg_dt            | DATE     | reg_dt",
            "open              | DATETIME | open_dt",
            "issue_name        | DATE     | issue_name_dt",
            // 날짜 타입이 아니면 _date여도 _dt를 붙이지 않는다
            "created_date      | STRING   | created_date",
    })
    @DisplayName("헤더 하나를 표준 컬럼명으로 바꾼다")
    void convertsOne(String header, ColumnDataType type, String expected) {
        assertThat(one(header, type)).isEqualTo(expected);
    }

    @Test
    @DisplayName("결과가 겹치면 접미사 앞에 _2, _3을 넣는다. 순번 대체명은 헤더 위치를 쓴다")
    void deduplicates() {
        List<String> result = StdNameConverter.convert(
                List.of("station_name", "Station Name", "station명", "대여소", "대여소2", "id", "ID"),
                List.of(STRING, STRING, STRING, STRING, STRING, INTEGER, INTEGER));

        assertThat(result).containsExactly(
                "station_nm", "station_2_nm", "station_3_nm", "col_4", "col_5", "id", "id_2");
    }

    @Test
    @DisplayName("변환 결과는 DatasetColumn std_name 형식을 만족한다")
    void resultMatchesStdNamePattern() {
        List<String> result = StdNameConverter.convert(
                List.of("__A__", "가나다", "9", "x-y-z코드"), List.of(STRING, STRING, STRING, STRING));

        assertThat(result).containsExactly("a", "col_2", "col_3", "x_y_z_cd")
                .allMatch(name -> name.matches("^[a-z][a-z0-9_]*$"));
    }

    @Test
    @DisplayName("결과가 200자면 허용하고, 접미사·중복 번호로 200자를 넘으면 거부한다")
    void lengthBoundary() {
        assertThat(one("a".repeat(200), STRING)).hasSize(200);
        assertThat(one("a".repeat(197), DATE)).hasSize(200);

        assertThatThrownBy(() -> one("a".repeat(198), DATE)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StdNameConverter.convert(
                List.of("a".repeat(200), "A".repeat(200)), List.of(STRING, STRING)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2번째");
    }

    @Test
    @DisplayName("헤더 수와 타입 수가 다르면 거부한다")
    void sizeMismatch() {
        assertThatThrownBy(() -> StdNameConverter.convert(List.of("a"), Collections.emptyList()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
