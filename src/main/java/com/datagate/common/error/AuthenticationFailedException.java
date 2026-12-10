package com.datagate.common.error;

import org.springframework.http.HttpStatus;

/**
 * 로그인 실패 (401). 어떤 값이 틀렸는지(테넌트·이메일·비밀번호·상태) 구분하지 않고 항상 같은 메시지를 쓴다.
 * 가입된 이메일이나 테넌트 code를 응답으로 알아낼 수 없게 하기 위해서다.
 */
public class AuthenticationFailedException extends BusinessException {

    public static final String MESSAGE = "테넌트 code, 이메일 또는 비밀번호가 올바르지 않습니다.";

    public AuthenticationFailedException() {
        super(HttpStatus.UNAUTHORIZED, "AUTHENTICATION_FAILED", MESSAGE);
    }
}
