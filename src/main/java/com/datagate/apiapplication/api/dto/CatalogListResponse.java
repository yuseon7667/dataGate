package com.datagate.apiapplication.api.dto;

import com.datagate.apiapplication.infra.PublishedDatasetQuery.CatalogItem;
import org.springframework.data.domain.Page;

import java.time.LocalDateTime;
import java.util.List;

/** 공개 카탈로그 목록. 공개해도 되는 데이터셋 메타데이터만 담는다. */
public record CatalogListResponse(
        List<Item> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext
) {

    public record Item(long datasetId, String name, long ownerTenantId, String ownerTenantName,
                       int datasetVersion, long rowCount, LocalDateTime updatedAt) {
    }

    public static CatalogListResponse from(Page<CatalogItem> page) {
        List<Item> items = page.getContent().stream()
                .map(c -> new Item(c.datasetId(), c.name(), c.ownerTenantId(), c.ownerTenantName(),
                        c.datasetVersion(), c.rowCount(), c.updatedAt()))
                .toList();
        return new CatalogListResponse(items, page.getNumber(), page.getSize(), page.getTotalElements(),
                page.getTotalPages(), page.hasNext());
    }
}
