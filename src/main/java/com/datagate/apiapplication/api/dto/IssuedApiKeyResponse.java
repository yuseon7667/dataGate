package com.datagate.apiapplication.api.dto;

import com.datagate.apikey.application.IssuedApiKey;

import java.time.LocalDateTime;

/**
 * API 키 발급 응답. apiKey(원문)는 이 응답에서 <b>한 번만</b> 나간다. 서버에는 해시만 남아 다시 보여줄 수 없다.
 * toString에 원문을 넣지 않는다.
 */
public record IssuedApiKeyResponse(Long applicationId, String apiKey, String prefix, LocalDateTime expiresAt) {

    public static IssuedApiKeyResponse from(IssuedApiKey issued) {
        return new IssuedApiKeyResponse(issued.applicationId(), issued.rawKey(), issued.prefix(), issued.expiresAt());
    }

    @Override
    public String toString() {
        return "IssuedApiKeyResponse[applicationId=" + applicationId + ", prefix=" + prefix + ", apiKey=***, expiresAt="
                + expiresAt + "]";
    }
}
