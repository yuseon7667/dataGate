package com.datagate.apiapplication.api.dto;

/**
 * 반려 요청. 사유는 필수이고 앞뒤 공백을 뺀 기준 1~500자라 ApiApplication.reject에서 한 번만 검증한다 (없으면 400).
 */
public record RejectRequest(String reason) {
}
