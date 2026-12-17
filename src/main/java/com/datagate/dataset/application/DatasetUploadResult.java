package com.datagate.dataset.application;

import com.datagate.dataset.domain.ColumnDataType;
import com.datagate.dataset.domain.Dataset;

import java.util.List;

/**
 * CSV 업로드 결과. 트랜잭션 안에서 만들어 두어 컨트롤러가 지연 로딩 없이 응답을 만들 수 있게 한다.
 *
 * @param scanMs  1차 읽기(검증·타입 판단) 시간
 * @param loadMs  컬럼 교체·기존 행 삭제·2차 읽기와 batchUpdate 적재 시간
 * @param totalMs 서비스 전체 시간 (커밋 제외)
 */
public record DatasetUploadResult(
        long datasetId,
        int datasetVersion,
        long rowCount,
        List<Column> columns,
        long scanMs,
        long loadMs,
        long totalMs
) {

    public record Column(int ordinalPosition, String sourceName, String stdName, ColumnDataType dataType) {
    }

    static DatasetUploadResult of(Dataset dataset, long scanMs, long loadMs, long totalMs) {
        List<Column> columns = dataset.getColumns().stream()
                .map(c -> new Column(c.getOrdinalPosition(), c.getSourceName(), c.getStdName(), c.getDataType()))
                .toList();
        return new DatasetUploadResult(dataset.getId(), dataset.getDatasetVersion(), dataset.getRowCount(), columns,
                scanMs, loadMs, totalMs);
    }
}
