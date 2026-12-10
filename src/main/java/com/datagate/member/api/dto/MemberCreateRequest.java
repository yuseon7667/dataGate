package com.datagate.member.api.dto;

import com.datagate.member.domain.MemberRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 회원 추가 요청. 테넌트는 받지 않는다 (요청자 토큰의 tenantId를 쓴다).
 *
 * @param password 초기 비밀번호. 이메일 초대·비밀번호 변경은 1개월 범위 밖이다.
 */
public record MemberCreateRequest(
        @NotBlank @Email @Size(max = 255) String email,
        @NotBlank @Size(min = 8, max = 64) String password,
        @NotNull MemberRole role
) {
    /** 로그·디버그 출력에 비밀번호가 남지 않게 한다. */
    @Override
    public String toString() {
        return "MemberCreateRequest[email=" + email + ", password=****, role=" + role + "]";
    }
}
