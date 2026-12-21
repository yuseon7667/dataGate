package com.datagate.openapi.api.dto;

import com.datagate.openapi.application.OpenApiDatasetService.RowPage;

import java.util.List;
import java.util.Map;

/**
 * Open API 행 한 페이지. values는 std_name → 원본 문자열(결정 8), 컬럼 순서대로.
 * nextCursor는 다음 페이지가 없으면 null.
 */
public record RowPageResponse(long datasetId, int datasetVersion, List<Row> rows, int size, boolean hasNext, String nextCursor) {

    public static RowPageResponse from(RowPage page) {
        return new RowPageResponse(
                page.datasetId(),
                page.datasetVersion(),
                page.rows().stream().map(r -> new Row(r.rowNo(), r.values())).toList(),
                page.size(),
                page.hasNext(),
                page.nextCursor());
    }

    public record Row(long rowNo, Map<String, String> values) {
    }
}
