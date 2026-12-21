package com.datagate.openapi.domain;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Open API 행 조회의 필터: 표준 컬럼명(std_name) → 찾을 값 (FR-08, 결정 6). 모든 조건을 AND로 묶고, 값은 정확히 같아야 한다.
 *
 * <p>std_name은 SQL에 경로로 들어가므로 데이터셋 컬럼 목록에 있는 것만 허용한다 ({@link #requireKnown}).
 * 값은 빈 문자열도 허용한다 (CSV 빈 칸을 찾는다, 결정 B-G).
 */
public final class RowFilters {

    private static final RowFilters NONE = new RowFilters(Map.of());

    private final Map<String, String> conditions;

    private RowFilters(Map<String, String> conditions) {
        this.conditions = conditions;
    }

    public static RowFilters none() {
        return NONE;
    }

    /** @param conditions std_name → 값. 입력 순서를 유지한다 */
    public static RowFilters of(Map<String, String> conditions) {
        conditions.forEach((name, value) -> {
            if (name == null || name.isEmpty()) {
                throw new IllegalArgumentException("필터 컬럼명이 비어 있습니다.");
            }
            if (value == null) {
                throw new IllegalArgumentException("필터 값이 없습니다: " + name);
            }
        });
        return new RowFilters(Collections.unmodifiableMap(new LinkedHashMap<>(conditions)));
    }

    /**
     * @param stdNames 데이터셋의 표준 컬럼명 목록
     * @throws IllegalArgumentException 목록에 없는 컬럼 (400). 메시지에 컬럼명을 넣는다 (이용자가 고칠 수 있게)
     */
    public void requireKnown(Collection<String> stdNames) {
        for (String name : conditions.keySet()) {
            if (!stdNames.contains(name)) {
                throw new IllegalArgumentException("데이터셋에 없는 컬럼입니다: " + name);
            }
        }
    }

    public Map<String, String> conditions() {
        return conditions;
    }

    public boolean isEmpty() {
        return conditions.isEmpty();
    }
}
