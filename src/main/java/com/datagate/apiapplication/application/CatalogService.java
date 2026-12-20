package com.datagate.apiapplication.application;

import com.datagate.apiapplication.infra.PublishedDatasetQuery;
import com.datagate.apiapplication.infra.PublishedDatasetQuery.CatalogItem;
import com.datagate.common.tenant.TenantContext;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 공개 카탈로그 (FR-06 결정 ①): 다른 테넌트의 PUBLISHED 데이터셋 목록. 활용 신청할 대상을 찾는 화면이다.
 * 테넌트 필터를 우회하는 조회라 {@link PublishedDatasetQuery}를 통해서만 읽는다.
 */
@Service
public class CatalogService {

    public static final int MAX_PAGE_SIZE = 100;

    private final PublishedDatasetQuery publishedDatasetQuery;

    public CatalogService(PublishedDatasetQuery publishedDatasetQuery) {
        this.publishedDatasetQuery = publishedDatasetQuery;
    }

    /**
     * @throws IllegalArgumentException 400 page가 음수이거나 size가 1~100 밖
     * @throws IllegalStateException TenantContext가 비어 있음
     */
    @Transactional(readOnly = true)
    public Page<CatalogItem> list(int page, int size) {
        PageRanges.check(page, size, MAX_PAGE_SIZE);
        Long tenantId = TenantContext.require();
        PageRequest pageable = PageRequest.of(page, size);
        List<CatalogItem> items = publishedDatasetQuery.findPublished(tenantId, (int) pageable.getOffset(), size);
        return new PageImpl<>(items, pageable, publishedDatasetQuery.countPublished(tenantId));
    }
}
