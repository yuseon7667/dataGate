package com.datagate.openapi.api;

import com.datagate.openapi.application.RateLimitCounter;
import com.datagate.openapi.application.RateLimitProperties;
import com.datagate.openapi.application.RateLimiter;
import com.datagate.openapi.domain.OpenApiPrincipal;
import com.datagate.tenant.domain.TenantPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** 필터의 응답 모양(헤더·429 본문·통과 여부)을 서블릿 목 객체로 확인한다. 실제 체인 연결은 통합 테스트에서 본다. */
class RateLimitFilterTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    // 2026-12-23 23:59:59 KST
    private static final Instant NOW = Instant.parse("2026-12-23T14:59:59Z");
    private static final long RESET = Instant.parse("2026-12-23T15:00:00Z").getEpochSecond();
    private static final RateLimitProperties PROPERTIES = new RateLimitProperties(SEOUL,
            Map.of(TenantPlan.FREE, 3L, TenantPlan.BASIC, 5L, TenantPlan.PRO, 100L));

    private final MockHttpServletRequest request = new MockHttpServletRequest("GET", "/open-api/v1/datasets/1");
    private final MockHttpServletResponse response = new MockHttpServletResponse();
    private final MockFilterChain chain = new MockFilterChain();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static RateLimitFilter filter(RateLimitCounter counter) {
        RateLimiter limiter = new RateLimiter(counter, PROPERTIES, Clock.fixed(NOW, SEOUL));
        return new RateLimitFilter(limiter, JsonMapper.builder().build());
    }

    private static void authenticate() {
        SecurityContextHolder.getContext().setAuthentication(
                new ApiKeyAuthentication(new OpenApiPrincipal(1L, 10L, TenantPlan.FREE)));
    }

    @Test
    @DisplayName("인증 안 된 요청은 세지 않고 헤더 없이 통과시킨다")
    void unauthenticatedPassesWithoutCounting() throws Exception {
        boolean[] called = {false};

        filter((id, date, limit) -> {
            called[0] = true;
            return 1;
        }).doFilter(request, response, chain);

        assertThat(called[0]).isFalse();
        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getHeader(RateLimitFilter.REMAINING_HEADER)).isNull();
    }

    @Test
    @DisplayName("허용: Limit·Remaining·Reset 헤더를 붙이고 다음 필터로 넘긴다. Retry-After는 없다")
    void allowedAddsHeaders() throws Exception {
        authenticate();

        filter((id, date, limit) -> 1).doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(RateLimitFilter.LIMIT_HEADER)).isEqualTo("3");
        assertThat(response.getHeader(RateLimitFilter.REMAINING_HEADER)).isEqualTo("2");
        assertThat(response.getHeader(RateLimitFilter.RESET_HEADER)).isEqualTo(String.valueOf(RESET));
        assertThat(response.getHeader("Retry-After")).isNull();
    }

    @Test
    @DisplayName("거부: 429 + Remaining 0 + Retry-After + RATE_LIMIT_EXCEEDED 본문, 다음 필터로 넘기지 않는다")
    void rejectedWrites429() throws Exception {
        authenticate();

        filter((id, date, limit) -> RateLimitCounter.REJECTED).doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNull();
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader(RateLimitFilter.LIMIT_HEADER)).isEqualTo("3");
        assertThat(response.getHeader(RateLimitFilter.REMAINING_HEADER)).isEqualTo("0");
        assertThat(response.getHeader(RateLimitFilter.RESET_HEADER)).isEqualTo(String.valueOf(RESET));
        assertThat(response.getHeader("Retry-After")).isEqualTo("1");
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(response.getContentAsString(StandardCharsets.UTF_8))
                .isEqualTo("{\"code\":\"RATE_LIMIT_EXCEEDED\",\"message\":\"일일 호출 한도를 초과했습니다.\"}");
    }

    @Test
    @DisplayName("Redis 장애(fail-open): 헤더 없이 통과시킨다")
    void redisDownPassesWithoutHeaders() throws Exception {
        authenticate();

        filter((id, date, limit) -> {
            throw new RedisConnectionFailureException("down");
        }).doFilter(request, response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader(RateLimitFilter.LIMIT_HEADER)).isNull();
        assertThat(response.getHeader(RateLimitFilter.REMAINING_HEADER)).isNull();
        assertThat(response.getHeader(RateLimitFilter.RESET_HEADER)).isNull();
    }
}
