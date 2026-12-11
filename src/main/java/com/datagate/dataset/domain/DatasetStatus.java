package com.datagate.dataset.domain;

/**
 * 데이터셋 상태. DRAFT → PUBLISHED → DEPRECATED.
 * 전이는 Dataset의 도메인 메서드로만 한다 (12/13, FR-05).
 */
public enum DatasetStatus {
    DRAFT,
    PUBLISHED,
    DEPRECATED
}
