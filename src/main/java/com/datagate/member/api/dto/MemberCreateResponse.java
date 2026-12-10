package com.datagate.member.api.dto;

import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;

public record MemberCreateResponse(Long memberId, String email, MemberRole role) {

    public static MemberCreateResponse from(Member member) {
        return new MemberCreateResponse(member.getId(), member.getEmail(), member.getRole());
    }
}
