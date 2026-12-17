package com.datagate.common.error;

import org.springframework.http.HttpStatus;

/**
 * 현재 상태에서 허용되지 않는 동작 (409). 예: DRAFT가 아닌 데이터셋 공개, DEPRECATED 데이터셋에 업로드.
 *
 * <p>IllegalStateException을 409로 일괄 처리하지 않는다. 프레임워크·라이브러리가 던지는 IllegalStateException까지
 * 409가 되기 때문이다. 상태 전이 규칙 위반은 이 예외로만 알린다 (FR-05, FR-06에서도 사용).
 */
public class InvalidStateException extends BusinessException {

    public InvalidStateException(String message) {
        super(HttpStatus.CONFLICT, "INVALID_STATE", message);
    }
}
