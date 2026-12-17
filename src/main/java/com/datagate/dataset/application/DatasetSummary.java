package com.datagate.dataset.application;

import com.datagate.dataset.domain.ColumnDataType;
import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.domain.DatasetStatus;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 데이터셋 한 건 (NFR-02 목록, FR-03 단건 조회). OSIV가 꺼져 있어 컬럼(LAZY)은 서비스 트랜잭션 안에서 이 record로 옮긴다.
 * 테넌트(LAZY)는 넣지 않는다. 넣으면 테넌트 쪽 N+1이 하나 더 생기고, 요청자 테넌트라 응답에 필요도 없다.
 */
public record DatasetSummary(
        long datasetId,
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

    static DatasetSummary from(Dataset dataset) {
        List<Column> columns = dataset.getColumns().stream()
                .map(c -> new Column(c.getOrdinalPosition(), c.getSourceName(), c.getStdName(), c.getDataType()))
                .toList();
        return new DatasetSummary(dataset.getId(), dataset.getName(), dataset.getStatus(), dataset.getDatasetVersion(),
                dataset.getRowCount(), dataset.getCreatedAt(), dataset.getUpdatedAt(), columns);
    }
}
