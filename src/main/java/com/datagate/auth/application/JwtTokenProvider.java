package com.datagate.auth.application;

import com.datagate.common.config.JwtConfig;
import com.datagate.common.config.JwtProperties;
import com.datagate.member.domain.Member;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Access Token 발급. claim: sub=memberId, tenantId, role, 만료 = 발급 시각 + jwt.access-token-validity.
 * tenantId는 12/17 테넌트 필터(FR-03)에서 쓴다.
 */
@Component
public class JwtTokenProvider {

    static final String ISSUER = "datagate";

    private final JwtEncoder jwtEncoder;
    private final Clock clock;
    private final Duration validity;

    public JwtTokenProvider(JwtEncoder jwtEncoder, Clock clock, JwtProperties properties) {
        this.jwtEncoder = jwtEncoder;
        this.clock = clock;
        this.validity = properties.accessTokenValidity();
    }

    public IssuedToken issue(Member member) {
        Instant now = clock.instant();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(String.valueOf(member.getId()))
                .issuedAt(now)
                .expiresAt(now.plus(validity))
                .claim(JwtConfig.TENANT_ID_CLAIM, member.getTenant().getId())
                .claim(JwtConfig.ROLE_CLAIM, member.getRole().name())
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(token, validity.toSeconds());
    }

    public record IssuedToken(String value, long expiresInSeconds) {
    }
}
