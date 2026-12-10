package com.datagate.auth.api.dto;

public record SignupResponse(Long tenantId, String tenantCode, Long memberId) {
}
