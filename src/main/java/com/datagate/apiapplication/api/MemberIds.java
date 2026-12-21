package com.datagate.apiapplication.api;

import org.springframework.security.oauth2.jwt.Jwt;

/** 토큰의 sub(회원 ID)를 꺼낸다. JwtTokenProvider가 sub에 회원 ID를 넣는다. */
final class MemberIds {

    private MemberIds() {
    }

    static Long of(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }
}
