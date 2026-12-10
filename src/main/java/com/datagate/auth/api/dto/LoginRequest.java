package com.datagate.auth.api.dto;

import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank String tenantCode,
        @NotBlank String email,
        @NotBlank String password
) {
    /** 로그·디버그 출력에 비밀번호가 남지 않게 한다. */
    @Override
    public String toString() {
        return "LoginRequest[tenantCode=" + tenantCode + ", email=" + email + ", password=****]";
    }
}
