package com.datagate.export.domain;

/** 다운로드 작업 상태. PENDING → PROCESSING → COMPLETED / FAILED. 재시도하면 PROCESSING → PENDING */
public enum ExportJobStatus {
    PENDING,
    PROCESSING,
    COMPLETED,
    FAILED
}
