package com.datagate.dataset.domain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * CSV 헤더(원본 컬럼명)를 표준 컬럼명(std_name)으로 바꾼다. CLAUDE.md 표준용어 규칙: 코드 _cd, 이름 _nm, 일시 _dt.
 *
 * <p>변환 순서
 * <ol>
 *   <li>어간: 소문자로 바꾸고 영문·숫자 아닌 문자는 밑줄로 바꾼다. 영문이 하나도 안 남으면(예: 한글 헤더) {@code col_{순번}},
 *       숫자로 시작하면 앞에 {@code col_}을 붙인다</li>
 *   <li>접미사: 타입이 DATE·DATETIME이면 _dt. 아니면 헤더가 code·코드로 끝나면 _cd, name·명·이름으로 끝나면 _nm.
 *       어간이 이미 _code/_cd, _name/_nm, _date/_datetime/_dt로 끝나면 그 부분을 접미사로 바꾼다 (station_code → station_cd)</li>
 *   <li>중복: 같은 이름이 이미 있으면 접미사 앞에 _2, _3을 넣는다 (station_nm, station_2_nm)</li>
 * </ol>
 *
 * <p>한계: 한글 "명"으로 끝나는 헤더는 모두 이름으로 본다 (예: 설명 → col_n_nm). 표준용어 사전은 범위 밖이다.
 */
public final class StdNameConverter {

    private static final String FALLBACK_PREFIX = "col_";

    private StdNameConverter() {
    }

    /**
     * @param headers 원본 헤더 (순서대로)
     * @param types   헤더와 같은 순서의 판단된 타입
     * @return 헤더와 같은 순서의 std_name 목록. 서로 겹치지 않는다
     * @throws IllegalArgumentException 결과가 {@link DatasetColumn#NAME_MAX_LENGTH}자를 넘는 경우
     */
    public static List<String> convert(List<String> headers, List<ColumnDataType> types) {
        if (headers.size() != types.size()) {
            throw new IllegalArgumentException("헤더 수와 타입 수가 다릅니다.");
        }
        List<String> result = new ArrayList<>(headers.size());
        Set<String> used = new HashSet<>();
        for (int i = 0; i < headers.size(); i++) {
            String header = headers.get(i).strip();
            Suffix suffix = Suffix.of(header, types.get(i));
            String stem = suffix.stripFrom(stem(header, i + 1));

            String name = suffix.appendTo(stem);
            for (int n = 2; used.contains(name); n++) {
                name = suffix.appendTo(stem + "_" + n);
            }
            if (name.length() > DatasetColumn.NAME_MAX_LENGTH) {
                throw new IllegalArgumentException(
                        (i + 1) + "번째 헤더의 표준 컬럼명이 " + DatasetColumn.NAME_MAX_LENGTH + "자를 넘습니다.");
            }
            used.add(name);
            result.add(name);
        }
        return result;
    }

    private static String stem(String header, int ordinal) {
        String stem = header.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (!stem.matches(".*[a-z].*")) {
            return FALLBACK_PREFIX + ordinal;
        }
        if (Character.isDigit(stem.charAt(0))) {
            return FALLBACK_PREFIX + stem;
        }
        return stem;
    }

    private enum Suffix {
        CD("_cd", List.of("_code", "_cd")),
        NM("_nm", List.of("_name", "_nm")),
        DT("_dt", List.of("_datetime", "_date", "_dt")),
        NONE("", List.of());

        private final String value;
        private final List<String> replaceable;

        Suffix(String value, List<String> replaceable) {
            this.value = value;
            this.replaceable = replaceable;
        }

        static Suffix of(String header, ColumnDataType type) {
            if (type == ColumnDataType.DATE || type == ColumnDataType.DATETIME) {
                return DT;
            }
            String lower = header.toLowerCase(Locale.ROOT);
            if (lower.endsWith("code") || lower.endsWith("코드") || lower.endsWith("_cd")) {
                return CD;
            }
            if (lower.endsWith("name") || lower.endsWith("명") || lower.endsWith("이름") || lower.endsWith("_nm")) {
                return NM;
            }
            return NONE;
        }

        /** 어간 끝의 같은 뜻 표현(_code 등)을 떼어 낸다. 떼면 비는 경우(어간이 code 하나)는 그대로 둔다. */
        String stripFrom(String stem) {
            for (String ending : replaceable) {
                if (stem.endsWith(ending) && stem.length() > ending.length()) {
                    return stem.substring(0, stem.length() - ending.length());
                }
            }
            return stem;
        }

        String appendTo(String stem) {
            return stem + value;
        }
    }
}
