package com.datagate.openapi.api;

import com.datagate.openapi.domain.RowFilters;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RowQueryParamsTest {

    private static MultiValueMap<String, String> params(String... nameValues) {
        MultiValueMap<String, String> map = new LinkedMultiValueMap<>();
        for (int i = 0; i < nameValues.length; i += 2) {
            map.add(nameValues[i], nameValues[i + 1]);
        }
        return map;
    }

    @Test
    @DisplayName("파라미터가 없으면 필터 없음, size·cursor null")
    void empty() {
        RowQueryParams query = RowQueryParams.from(params());

        assertThat(query.filters().isEmpty()).isTrue();
        assertThat(query.size()).isNull();
        assertThat(query.cursor()).isNull();
    }

    @Test
    @DisplayName("filter. 접두사를 떼고 순서를 유지한다, 빈 값도 조건, size·cursor는 따로")
    void parses() {
        RowQueryParams query = RowQueryParams.from(params(
                "filter.station_nm", "강남", "size", "50", "filter.memo", "", "cursor", "abc"));

        assertThat(query.filters().conditions()).containsExactly(Map.entry("station_nm", "강남"), Map.entry("memo", ""));
        assertThat(query.size()).isEqualTo(50);
        assertThat(query.cursor()).isEqualTo("abc");
    }

    @Test
    @DisplayName("std_name이 size·cursor여도 filter. 접두사가 있으면 필터다")
    void reservedNamesAsFilters() {
        RowQueryParams query = RowQueryParams.from(params("filter.size", "L", "filter.cursor", "x"));

        assertThat(query.filters().conditions()).containsOnlyKeys("size", "cursor");
        assertThat(query.size()).isNull();
    }

    @Test
    @DisplayName("400: 알 수 없는 이름, 같은 이름 두 번(필터·size), size가 숫자 아님, 빈 컬럼명")
    void rejects() {
        assertThatThrownBy(() -> RowQueryParams.from(params("station_nm", "강남")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("station_nm");
        assertThatThrownBy(() -> RowQueryParams.from(params("filter.a", "1", "filter.a", "2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RowQueryParams.from(params("size", "1", "size", "2")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RowQueryParams.from(params("size", "ten")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RowQueryParams.from(params("filter.", "x")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("RowFilters.requireKnown: 컬럼 목록에 없는 이름은 400, 있으면 통과")
    void requireKnown() {
        RowFilters filters = RowFilters.of(Map.of("station_nm", "강남"));

        filters.requireKnown(List.of("station_nm", "line_cd"));
        assertThatThrownBy(() -> filters.requireKnown(List.of("line_cd")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("station_nm");
    }
}
