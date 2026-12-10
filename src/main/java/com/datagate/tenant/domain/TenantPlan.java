package com.datagate.tenant.domain;

/**
 * 구독 요금제. 요금제별 일 호출 한도(rate limit)는 3주차 FR-09에서 정한다.
 */
public enum TenantPlan {
    FREE,
    BASIC,
    PRO
}
