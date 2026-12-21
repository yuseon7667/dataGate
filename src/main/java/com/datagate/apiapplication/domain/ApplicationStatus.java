package com.datagate.apiapplication.domain;

/**
 * 활용 신청 상태. REQUESTED → APPROVED 또는 REQUESTED → REJECTED 한 번만 바뀐다 (FR-06).
 *
 * <p>허용되는 전이는 {@link #canTransitionTo}에만 정의한다. 실제 변경은 ApiApplication의 도메인 메서드(approve, reject)로만 한다.
 */
public enum ApplicationStatus {
    REQUESTED,
    APPROVED,
    REJECTED;

    /** 처리된 신청(APPROVED·REJECTED)은 다시 바뀌지 않는다. 재신청은 새 신청 레코드로 한다. */
    public boolean canTransitionTo(ApplicationStatus next) {
        return this == REQUESTED && (next == APPROVED || next == REJECTED);
    }
}
