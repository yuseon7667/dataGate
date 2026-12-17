package com.datagate.common.tenant;

import com.datagate.common.config.JwtConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TenantContextFilterTest {

    private final TenantContextFilter filter = new TenantContextFilter(JsonMapper.builder().build());
    private final MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/datasets/1/publish");
    private final MockHttpServletResponse response = new MockHttpServletResponse();

    /** 다음 필터가 실행될 때 본 TenantContext */
    private final List<Optional<Long>> seen = new ArrayList<>();
    private final FilterChain recordingChain = (req, res) -> seen.add(TenantContext.current());

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    @Test
    @DisplayName("JWT의 tenantId 클레임으로 채우고, 요청이 끝나면 비운다")
    void setsFromJwtAndClears() throws Exception {
        authenticate(jwt(42));

        filter.doFilter(request, response, recordingChain);

        assertThat(seen).containsExactly(Optional.of(42L));
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    @DisplayName("다음 필터·컨트롤러에서 예외가 나도 비운다")
    void clearsWhenChainThrows() {
        authenticate(jwt(42));
        FilterChain failing = (req, res) -> {
            throw new ServletException("boom");
        };

        assertThatThrownBy(() -> filter.doFilter(request, response, failing)).isInstanceOf(ServletException.class);

        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    @DisplayName("인증되지 않은 요청(가입·로그인)은 빈 채로 지나간다")
    void unauthenticatedPassesEmpty() throws Exception {
        filter.doFilter(request, response, recordingChain);

        assertThat(seen).containsExactly(Optional.empty());
    }

    @Test
    @DisplayName("JWT가 아닌 인증은 TenantContext를 채우지 않는다")
    void nonJwtAuthentication() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated("u", null, List.of()));

        filter.doFilter(request, response, recordingChain);

        assertThat(seen).containsExactly(Optional.empty());
    }

    @Test
    @DisplayName("인증됐는데 tenantId 클레임이 없으면 401이고 다음으로 넘기지 않는다")
    void missingTenantClaim() throws Exception {
        authenticate(Jwt.withTokenValue("t").header("alg", "HS256").subject("1").claim(JwtConfig.ROLE_CLAIM, "OWNER")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build());

        filter.doFilter(request, response, recordingChain);

        assertThat(seen).isEmpty();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString())
                .contains("AUTHENTICATION_FAILED")
                .contains(TenantContextFilter.MISSING_TENANT_MESSAGE);
        assertThat(TenantContext.current()).isEmpty();
    }

    @Test
    @DisplayName("이전 요청에서 남은 값이 있어도 다음 요청 처리 후에는 비어 있다 (스레드 재사용)")
    void noLeakBetweenRequests() throws Exception {
        authenticate(jwt(1));
        filter.doFilter(request, response, recordingChain);
        SecurityContextHolder.clearContext();

        filter.doFilter(new MockHttpServletRequest("POST", "/api/auth/login"), new MockHttpServletResponse(), recordingChain);

        assertThat(seen).containsExactly(Optional.of(1L), Optional.empty());
    }

    private static Jwt jwt(long tenantId) {
        return Jwt.withTokenValue("t").header("alg", "HS256").subject("1")
                .claim(JwtConfig.TENANT_ID_CLAIM, tenantId).claim(JwtConfig.ROLE_CLAIM, "OWNER")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
    }

    private static void authenticate(Jwt jwt) {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
    }
}
