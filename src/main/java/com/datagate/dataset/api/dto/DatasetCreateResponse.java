package com.datagate.dataset.api.dto;

import com.datagate.dataset.domain.Dataset;
import com.datagate.dataset.domain.DatasetStatus;

public record DatasetCreateResponse(Long datasetId, String name, DatasetStatus status, int datasetVersion) {

    public static DatasetCreateResponse from(Dataset dataset) {
        return new DatasetCreateResponse(dataset.getId(), dataset.getName(), dataset.getStatus(),
                dataset.getDatasetVersion());
    }
}
