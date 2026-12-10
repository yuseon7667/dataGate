package com.datagate.auth.api.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 회원가입: 테넌트와 OWNER 회원을 함께 만든다. 테넌트 code 형식은 도메인(Tenant)에서 검증한다.
 */
public record SignupRequest(
        @NotBlank @Size(max = 100) String tenantName,
        @NotBlank String tenantCode,
        @NotBlank @Email @Size(max = 255) String email,
        @NotBlank @Size(min = 8, max = 64) String password
) {
    /** 로그·디버그 출력에 비밀번호가 남지 않게 한다. */
    @Override
    public String toString() {
        return "SignupRequest[tenantName=" + tenantName + ", tenantCode=" + tenantCode + ", email=" + email + ", password=****]";
    }
}
