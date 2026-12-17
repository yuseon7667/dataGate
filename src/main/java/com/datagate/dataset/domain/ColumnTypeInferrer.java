package com.datagate.dataset.domain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 한 컬럼의 값을 차례로 받아 {@link ColumnDataType}을 판단한다. 값을 저장하지 않아 행 수와 상관없이 메모리가 일정하다.
 *
 * <p>규칙
 * <ul>
 *   <li>빈 값(공백만 있는 값 포함)은 판단에서 뺀다. 값이 모두 비어 있으면 STRING</li>
 *   <li>아직 가능한 타입 후보를 들고 있다가, 맞지 않는 값이 나오면 후보에서 지운다</li>
 *   <li>남은 후보 중 BOOLEAN → INTEGER → DECIMAL → DATE → DATETIME 순서로 첫 번째를 고른다. 없으면 STRING</li>
 *   <li>BOOLEAN은 true/false(대소문자 무시)만. Y/N, 0/1은 BOOLEAN으로 보지 않는다</li>
 *   <li>숫자는 부호·소수점만 허용(지수·천 단위 쉼표 없음). 0으로 시작하는 여러 자리 정수부(예: 007)는 코드로 보고 숫자에서 뺀다</li>
 *   <li>INTEGER는 long 범위 안. 넘으면 DECIMAL</li>
 *   <li>DATE는 yyyy-MM-dd, DATETIME은 yyyy-MM-dd HH:mm:ss 또는 yyyy-MM-ddTHH:mm:ss. 없는 날짜(2월 30일)는 거부</li>
 *   <li>DATE와 DATETIME이 섞이면 STRING</li>
 * </ul>
 */
public class ColumnTypeInferrer {

    private static final List<ColumnDataType> PRIORITY = List.of(
            ColumnDataType.BOOLEAN, ColumnDataType.INTEGER, ColumnDataType.DECIMAL,
            ColumnDataType.DATE, ColumnDataType.DATETIME);

    private static final Pattern INTEGER_PATTERN = Pattern.compile("[+-]?(0|[1-9][0-9]*)");
    private static final Pattern DECIMAL_PATTERN = Pattern.compile("[+-]?(0|[1-9][0-9]*)(\\.[0-9]+)?");

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter DATETIME_SPACE = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter DATETIME_T = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);

    private final EnumSet<ColumnDataType> candidates = EnumSet.copyOf(PRIORITY);
    private boolean seenValue;

    /** 값 하나를 반영한다. null이나 빈 값은 무시한다. */
    public void accept(String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        seenValue = true;
        if (candidates.isEmpty()) {
            return; // 이미 STRING으로 확정
        }
        String v = value.strip();
        candidates.removeIf(type -> !matches(type, v));
    }

    /** 지금까지 받은 값으로 판단한 타입. 빈 값만 받았으면 STRING. */
    public ColumnDataType result() {
        if (!seenValue) {
            return ColumnDataType.STRING;
        }
        return PRIORITY.stream().filter(candidates::contains).findFirst().orElse(ColumnDataType.STRING);
    }

    static boolean matches(ColumnDataType type, String v) {
        return switch (type) {
            case BOOLEAN -> v.equalsIgnoreCase("true") || v.equalsIgnoreCase("false");
            case INTEGER -> isLong(v);
            case DECIMAL -> DECIMAL_PATTERN.matcher(v).matches();
            case DATE -> parses(v, DATE, false);
            case DATETIME -> parses(v, DATETIME_SPACE, true) || parses(v, DATETIME_T, true);
            case STRING -> true;
        };
    }

    private static boolean isLong(String v) {
        if (!INTEGER_PATTERN.matcher(v).matches()) {
            return false;
        }
        try {
            Long.parseLong(v);
            return true;
        } catch (NumberFormatException e) {
            return false; // long 범위 밖
        }
    }

    private static boolean parses(String v, DateTimeFormatter formatter, boolean withTime) {
        try {
            if (withTime) {
                LocalDateTime.parse(v, formatter);
            } else {
                LocalDate.parse(v, formatter);
            }
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }
}
