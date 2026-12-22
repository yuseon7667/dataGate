package com.datagate.usage.application;

import java.time.LocalDate;

/**
 * 집계 한 번의 결과 (FR-10).
 *
 * @param saved             upsert한 키 수
 * @param skipped           api_key에 없어 건너뛴 키 수
 * @param sourceUnavailable Redis에 접근하지 못해 아무것도 쓰지 않음
 */
public record UsageAggregationResult(LocalDate date, int saved, int skipped, boolean sourceUnavailable) {

    static UsageAggregationResult sourceUnavailable(LocalDate date) {
        return new UsageAggregationResult(date, 0, 0, true);
    }
}
