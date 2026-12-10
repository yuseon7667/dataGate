package com.datagate.auth.application;

import com.datagate.common.config.JwtConfig;
import com.datagate.common.config.JwtProperties;
import com.datagate.member.domain.Member;
import com.datagate.member.domain.MemberRole;
import com.datagate.tenant.domain.Tenant;
import com.datagate.tenant.domain.TenantPlan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.SecretKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 스프링 없이 JwtConfig의 빈 메서드를 직접 호출해 발급·검증을 확인한다.
 * 발급 시각과 검증 시각을 각각 고정 Clock으로 바꿔 만료 경계를 정확히 본다.
 */
class JwtTokenProviderTest {

    private static final String SECRET = "test-only-jwt-secret-not-for-production-0123456789";
    private static final Duration VALIDITY = Duration.ofHours(1);
    private static final Instant ISSUED_AT = Instant.parse("2026-12-10T00:00:00Z");

    private final JwtConfig config = new JwtConfig();
    private final JwtProperties properties = new JwtProperties(SECRET, VALIDITY);
    private final SecretKey key = config.jwtSecretKey(properties);

    private final JwtTokenProvider provider =
            new JwtTokenProvider(config.jwtEncoder(key), fixedAt(ISSUED_AT), properties);

    @Test
    @DisplayName("토큰에 memberId(sub), tenantId, role과 1시간 뒤 만료 시각이 담긴다")
    void claims() {
        JwtTokenProvider.IssuedToken token = provider.issue(member(10L, 7L, MemberRole.ADMIN));

        Jwt jwt = decoderAt(ISSUED_AT).decode(token.value());

        assertThat(jwt.getSubject()).isEqualTo("10");
        assertThat(jwt.<Number>getClaim(JwtConfig.TENANT_ID_CLAIM).longValue()).isEqualTo(7L);
        assertThat(jwt.getClaimAsString(JwtConfig.ROLE_CLAIM)).isEqualTo("ADMIN");
        assertThat(jwt.getIssuedAt()).isEqualTo(ISSUED_AT);
        assertThat(jwt.getExpiresAt()).isEqualTo(ISSUED_AT.plus(VALIDITY));
        assertThat(token.expiresInSeconds()).isEqualTo(3600);
    }

    @Test
    @DisplayName("만료 1초 전에는 검증을 통과한다")
    void validJustBeforeExpiry() {
        String token = provider.issue(member(1L, 1L, MemberRole.OWNER)).value();

        Jwt jwt = decoderAt(ISSUED_AT.plus(VALIDITY).minusSeconds(1)).decode(token);

        assertThat(jwt.getSubject()).isEqualTo("1");
    }

    @Test
    @DisplayName("만료 1초 뒤에는 검증에 실패한다 (clock skew 0초)")
    void rejectedAfterExpiry() {
        String token = provider.issue(member(1L, 1L, MemberRole.OWNER)).value();

        JwtDecoder decoder = decoderAt(ISSUED_AT.plus(VALIDITY).plusSeconds(1));

        assertThatThrownBy(() -> decoder.decode(token)).isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("다른 키로 서명한 토큰은 거부한다")
    void rejectedWithOtherKey() {
        JwtProperties otherProperties = new JwtProperties("another-test-only-secret-not-for-production-987654", VALIDITY);
        SecretKey otherKey = config.jwtSecretKey(otherProperties);
        String forged = new JwtTokenProvider(config.jwtEncoder(otherKey), fixedAt(ISSUED_AT), otherProperties)
                .issue(member(1L, 1L, MemberRole.OWNER)).value();

        assertThatThrownBy(() -> decoderAt(ISSUED_AT).decode(forged)).isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("JWT 비밀키가 32바이트보다 짧으면 설정 단계에서 막는다")
    void shortSecretRejected() {
        assertThatThrownBy(() -> new JwtProperties("a".repeat(31), VALIDITY))
                .isInstanceOf(IllegalStateException.class);
        assertThat(new JwtProperties("a".repeat(32), VALIDITY).secret()).hasSize(32);
    }

    private JwtDecoder decoderAt(Instant now) {
        return config.jwtDecoder(key, fixedAt(now));
    }

    private static Clock fixedAt(Instant instant) {
        return Clock.fixed(instant, ZoneOffset.UTC);
    }

    /** DB 없이 id가 채워진 엔티티를 만든다 (id는 원래 DB가 생성하므로 테스트에서만 직접 넣는다). */
    private static Member member(Long memberId, Long tenantId, MemberRole role) {
        Tenant tenant = new Tenant("테넌트", "tenant", TenantPlan.FREE);
        ReflectionTestUtils.setField(tenant, "id", tenantId);
        Member member = new Member(tenant, "a@d.io", "hash", role);
        ReflectionTestUtils.setField(member, "id", memberId);
        return member;
    }
}
