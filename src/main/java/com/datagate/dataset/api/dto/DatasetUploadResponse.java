package com.datagate.dataset.api.dto;

import com.datagate.dataset.application.DatasetUploadResult;
import com.datagate.dataset.domain.ColumnDataType;

import java.util.List;

public record DatasetUploadResponse(
        Long datasetId,
        int datasetVersion,
        long rowCount,
        List<Column> columns,
        long elapsedMs
) {

    public record Column(int ordinalPosition, String sourceName, String stdName, ColumnDataType dataType) {
    }

    public static DatasetUploadResponse from(DatasetUploadResult result) {
        List<Column> columns = result.columns().stream()
                .map(c -> new Column(c.ordinalPosition(), c.sourceName(), c.stdName(), c.dataType()))
                .toList();
        return new DatasetUploadResponse(result.datasetId(), result.datasetVersion(), result.rowCount(), columns,
                result.totalMs());
    }
}
