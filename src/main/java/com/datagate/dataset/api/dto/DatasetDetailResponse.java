package com.datagate.dataset.api.dto;

import com.datagate.dataset.application.DatasetSummary;
import com.datagate.dataset.domain.ColumnDataType;
import com.datagate.dataset.domain.DatasetStatus;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 데이터셋 단건 조회 응답 (FR-03). 목록 항목에 더해 컬럼의 원본 헤더(sourceName)를 보여 줘서
 * CSV 헤더가 어떤 표준 컬럼명(stdName)으로 바뀌었는지 확인할 수 있게 한다.
 */
public record DatasetDetailResponse(
        Long datasetId,
        String name,
        DatasetStatus status,
        int datasetVersion,
        long rowCount,
        LocalDateTime createdAt,
        LocalDateTime updatedAt,
        List<Column> columns
) {

    public record Column(int ordinalPosition, String sourceName, String stdName, ColumnDataType dataType) {
    }

    public static DatasetDetailResponse from(DatasetSummary s) {
        List<Column> columns = s.columns().stream()
                .map(c -> new Column(c.ordinalPosition(), c.sourceName(), c.stdName(), c.dataType()))
                .toList();
        return new DatasetDetailResponse(s.datasetId(), s.name(), s.status(), s.datasetVersion(), s.rowCount(),
                s.createdAt(), s.updatedAt(), columns);
    }
}
