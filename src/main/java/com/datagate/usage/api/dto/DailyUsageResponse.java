package com.datagate.usage.api.dto;

import com.datagate.usage.application.UsageQueryService.DailyUsageView;

import java.time.LocalDate;
import java.util.List;

/** 키별 일일 사용량 응답 (FR-10). days는 날짜 오름차순, 집계된 날만. */
public record DailyUsageResponse(Long applicationId, LocalDate from, LocalDate to, List<Day> days) {

    public static DailyUsageResponse from(DailyUsageView view) {
        List<Day> days = view.days().stream()
                .map(d -> new Day(d.getUsageDate(), d.getCallCount()))
                .toList();
        return new DailyUsageResponse(view.applicationId(), view.period().from(), view.period().to(), days);
    }

    public record Day(LocalDate usageDate, long callCount) {
    }
}
