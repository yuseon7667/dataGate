package com.datagate.dataset.api.dto;

import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.domain.DatasetStatus;

/** 상태 전이(publish, deprecate) 응답. */
public record DatasetStatusResponse(Long datasetId, DatasetStatus status, int datasetVersion) {

    public static DatasetStatusResponse from(Dataset dataset) {
        return new DatasetStatusResponse(dataset.getId(), dataset.getStatus(), dataset.getDatasetVersion());
    }
}
