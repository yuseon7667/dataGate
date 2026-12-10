package com.datagate.common.error;

/**
 * 에러 응답 본문. Problem Details(NFR-08)로 바꾸기 전까지 쓰는 간단한 형식.
 */
public record ErrorResponse(String code, String message) {
}
