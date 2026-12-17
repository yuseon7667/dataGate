package com.datagate.dataset.domain;

/**
 * 데이터셋 상태. DRAFT → PUBLISHED → DEPRECATED 한 방향으로만 간다 (FR-05).
 *
 * <p>허용되는 전이는 {@link #canTransitionTo}에만 정의한다. 실제 변경은 Dataset의 도메인 메서드(publish, deprecate)로만 한다.
 */
public enum DatasetStatus {
    DRAFT,
    PUBLISHED,
    DEPRECATED;

    /** 되돌리기, 단계 건너뛰기(DRAFT → DEPRECATED), 같은 상태로의 전이는 모두 허용하지 않는다. */
    public boolean canTransitionTo(DatasetStatus next) {
        return switch (this) {
            case DRAFT -> next == PUBLISHED;
            case PUBLISHED -> next == DEPRECATED;
            case DEPRECATED -> false;
        };
    }
}
