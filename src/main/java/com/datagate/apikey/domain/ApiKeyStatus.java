package com.datagate.apikey.domain;

/**
 * API 키 상태. 만료는 상태값보다 {@code expires_at}과 현재 시각으로 판단한다 ({@link ApiKey#isUsable}).
 * EXPIRED는 스케줄러(FR-07 PR B)가 나중에 맞춰 두는 표시다.
 */
public enum ApiKeyStatus {
    ACTIVE,
    REVOKED,
    EXPIRED
}
