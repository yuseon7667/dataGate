package com.datagate.openapi.api;

import com.datagate.openapi.domain.RowFilters;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 행 조회 쿼리 파라미터 해석 (FR-08, 결정 B-A·B-D). 허용하는 이름은 {@code size}, {@code cursor}, {@code filter.{std_name}}뿐이다.
 *
 * <p>알 수 없는 이름이나 같은 이름이 두 번 오면 400. 오타 난 필터를 조용히 무시하면 필터 없는 전체 행이 나가 결과를 오해하기 때문이다.
 * std_name이 데이터셋 컬럼인지는 서비스가 컬럼 목록으로 확인한다.
 *
 * @param size   null이면 서비스 기본값
 * @param cursor null이면 첫 페이지
 */
public record RowQueryParams(RowFilters filters, Integer size, String cursor) {

    static final String FILTER_PREFIX = "filter.";
    private static final String SIZE = "size";
    private static final String CURSOR = "cursor";

    /** @throws IllegalArgumentException 알 수 없는 파라미터, 중복, size가 숫자가 아님 (400) */
    public static RowQueryParams from(Map<String, List<String>> params) {
        Map<String, String> conditions = new LinkedHashMap<>();
        Integer size = null;
        String cursor = null;
        for (Map.Entry<String, List<String>> param : params.entrySet()) {
            String name = param.getKey();
            String value = single(name, param.getValue());
            if (name.startsWith(FILTER_PREFIX)) {
                conditions.put(name.substring(FILTER_PREFIX.length()), value);
            } else if (SIZE.equals(name)) {
                size = parseSize(value);
            } else if (CURSOR.equals(name)) {
                cursor = value;
            } else {
                throw new IllegalArgumentException("알 수 없는 파라미터입니다: " + name + " (필터는 filter.{컬럼명}=값)");
            }
        }
        return new RowQueryParams(conditions.isEmpty() ? RowFilters.none() : RowFilters.of(conditions), size, cursor);
    }

    private static String single(String name, List<String> values) {
        if (values == null || values.size() != 1) {
            throw new IllegalArgumentException("파라미터는 한 번만 쓸 수 있습니다: " + name);
        }
        return values.getFirst();
    }

    private static Integer parseSize(String value) {
        try {
            return Integer.valueOf(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("size는 숫자여야 합니다.");
        }
    }
}
