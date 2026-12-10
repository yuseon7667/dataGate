package com.datagate.common.error;

import org.springframework.http.HttpStatus;

/** 인증은 됐지만 권한이 없을 때 (403). */
public class ForbiddenException extends BusinessException {

    public static final String MESSAGE = "이 작업을 할 권한이 없습니다.";

    public ForbiddenException() {
        super(HttpStatus.FORBIDDEN, "FORBIDDEN", MESSAGE);
    }
}
