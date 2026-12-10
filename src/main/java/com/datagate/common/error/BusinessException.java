package com.datagate.common.error;

import org.springframework.http.HttpStatus;

/**
 * 비즈니스 규칙 위반. {@link GlobalExceptionHandler}가 status와 code로 응답을 만든다.
 */
public class BusinessException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public BusinessException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus getStatus() {
        return status;
    }

    public String getCode() {
        return code;
    }
}
