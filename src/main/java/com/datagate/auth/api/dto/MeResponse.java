package com.datagate.auth.api.dto;

/** 현재 토큰의 회원 정보. */
public record MeResponse(Long memberId, Long tenantId, String role) {
}
