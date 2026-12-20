package com.datagate.apiapplication.api.dto;

/**
 * 활용 신청 요청. 신청 사유는 선택이다. 데이터셋은 경로로, 신청자·테넌트는 토큰으로 정한다.
 * 본문 없이 보내도 된다.
 */
public record ApplyRequest(String reason) {
}
