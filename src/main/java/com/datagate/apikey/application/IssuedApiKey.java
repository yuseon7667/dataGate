package com.datagate.apikey.application;

import java.time.LocalDateTime;

/**
 * 방금 발급한 키. 원문(rawKey)은 이 값으로 발급 응답에 한 번만 나가고 어디에도 저장하지 않는다.
 * toString에 원문을 넣지 않는다 (실수로 로그에 찍혀도 노출되지 않게).
 */
public record IssuedApiKey(Long apiKeyId, Long applicationId, String rawKey, String prefix, LocalDateTime expiresAt) {

    @Override
    public String toString() {
        return "IssuedApiKey[apiKeyId=" + apiKeyId + ", applicationId=" + applicationId + ", prefix=" + prefix
                + ", rawKey=***, expiresAt=" + expiresAt + "]";
    }
}
