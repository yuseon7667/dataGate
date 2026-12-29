package com.datagate.export.application;

/** 파일을 만들 데이터셋이 더 이상 PUBLISHED가 아니다. 다시 해도 결과가 같아 재시도하지 않는다. */
class ExportSourceUnavailableException extends RuntimeException {

    ExportSourceUnavailableException(long datasetId) {
        super("데이터셋이 PUBLISHED가 아닙니다: datasetId=" + datasetId);
    }
}
