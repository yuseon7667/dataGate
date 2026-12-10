package com.datagate.common.error;

import org.springframework.http.HttpStatus;

/** 이미 존재하는 값으로 생성하려 할 때 (409). */
public class DuplicateException extends BusinessException {

    public DuplicateException(String message) {
        super(HttpStatus.CONFLICT, "DUPLICATE", message);
    }
}
