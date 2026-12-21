package com.datagate.openapi.application;

import com.datagate.common.error.BusinessException;
import com.datagate.openapi.domain.OpenApiPrincipal;
import com.datagate.openapi.infra.OpenApiDatasetQuery;
import com.datagate.openapi.infra.OpenApiDatasetQuery.PublishedColumn;
import com.datagate.openapi.infra.OpenApiDatasetQuery.PublishedDataset;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Open API 데이터셋 조회 (FR-08). 키의 데이터셋이 아니거나, 없거나, PUBLISHED가 아니면 모두 같은 404 (결정 3·4).
 * 다른 데이터셋이 있는지, 폐기됐는지를 응답으로 구분할 수 없게 한다.
 */
@Service
@Transactional(readOnly = true)
public class OpenApiDatasetService {

    static final String NOT_FOUND_MESSAGE = "데이터셋을 찾을 수 없습니다.";

    private final OpenApiDatasetQuery datasetQuery;

    public OpenApiDatasetService(OpenApiDatasetQuery datasetQuery) {
        this.datasetQuery = datasetQuery;
    }

    public DatasetView get(OpenApiPrincipal principal, long datasetId) {
        PublishedDataset dataset = findAccessible(principal, datasetId);
        return new DatasetView(dataset, datasetQuery.findColumns(dataset.datasetId()));
    }

    /**
     * 경로의 ID가 키의 데이터셋과 같은지 먼저 보고, 같을 때만 키의 데이터셋 ID로 조회한다.
     * PUBLISHED 확인은 호출마다 한다 (키 발급 뒤 폐기될 수 있다).
     */
    private PublishedDataset findAccessible(OpenApiPrincipal principal, long datasetId) {
        if (!principal.canAccess(datasetId)) {
            throw notFound();
        }
        return datasetQuery.findPublished(principal.datasetId()).orElseThrow(OpenApiDatasetService::notFound);
    }

    private static BusinessException notFound() {
        return new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", NOT_FOUND_MESSAGE);
    }

    public record DatasetView(PublishedDataset dataset, List<PublishedColumn> columns) {
    }
}
