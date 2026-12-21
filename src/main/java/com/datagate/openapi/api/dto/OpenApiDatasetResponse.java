package com.datagate.openapi.api.dto;

import com.datagate.openapi.application.OpenApiDatasetService.DatasetView;

import java.util.List;

/** Open API 데이터셋 메타데이터. 소유 테넌트 정보와 원본 헤더(sourceName)는 넣지 않는다. */
public record OpenApiDatasetResponse(long datasetId, String name, int datasetVersion, long rowCount, List<Column> columns) {

    public static OpenApiDatasetResponse from(DatasetView view) {
        return new OpenApiDatasetResponse(
                view.dataset().datasetId(),
                view.dataset().name(),
                view.dataset().datasetVersion(),
                view.dataset().rowCount(),
                view.columns().stream()
                        .map(c -> new Column(c.ordinalPosition(), c.stdName(), c.dataType()))
                        .toList());
    }

    public record Column(int ordinalPosition, String stdName, String dataType) {
    }
}
