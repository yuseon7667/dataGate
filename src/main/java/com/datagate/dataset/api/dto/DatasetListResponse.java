package com.datagate.dataset.api.dto;

import com.datagate.dataset.application.DatasetSummary;
import com.datagate.dataset.domain.ColumnDataType;
import com.datagate.dataset.domain.DatasetStatus;
import org.springframework.data.domain.Page;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 데이터셋 목록 응답 (NFR-02). Spring Data의 PageImpl을 그대로 직렬화하면 JSON 구조가 버전에 따라 바뀔 수 있어 직접 정한다.
 */
public record DatasetListResponse(
        List<Item> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext
) {

    public record Item(
            Long datasetId,
            String name,
            DatasetStatus status,
            int datasetVersion,
            long rowCount,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            List<Column> columns
    ) {
    }

    public record Column(int ordinalPosition, String stdName, ColumnDataType dataType) {
    }

    public static DatasetListResponse from(Page<DatasetSummary> page) {
        List<Item> items = page.getContent().stream().map(DatasetListResponse::toItem).toList();
        return new DatasetListResponse(items, page.getNumber(), page.getSize(), page.getTotalElements(),
                page.getTotalPages(), page.hasNext());
    }

    private static Item toItem(DatasetSummary s) {
        List<Column> columns = s.columns().stream()
                .map(c -> new Column(c.ordinalPosition(), c.stdName(), c.dataType()))
                .toList();
        return new Item(s.datasetId(), s.name(), s.status(), s.datasetVersion(), s.rowCount(), s.createdAt(),
                s.updatedAt(), columns);
    }
}
