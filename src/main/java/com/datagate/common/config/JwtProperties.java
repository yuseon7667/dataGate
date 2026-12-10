package com.datagate.common.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * JWT 설정 (jwt.*). secret은 환경변수 JWT_SECRET으로만 받고 코드·Git에 넣지 않는다.
 *
 * @param secret              HS256 서명 키. 32바이트 이상이어야 한다.
 * @param accessTokenValidity Access Token 유효 시간
 */
@ConfigurationProperties(prefix = "jwt")
public record JwtProperties(String secret, Duration accessTokenValidity) {

    static final int MIN_SECRET_BYTES = 32;

    public JwtProperties {
        // 값 자체는 예외 메시지·로그에 남기지 않는다
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("jwt.secret(JWT_SECRET)은 " + MIN_SECRET_BYTES + "바이트 이상이어야 합니다.");
        }
        if (accessTokenValidity == null || accessTokenValidity.isNegative() || accessTokenValidity.isZero()) {
            throw new IllegalStateException("jwt.access-token-validity는 0보다 커야 합니다.");
        }
    }
}
