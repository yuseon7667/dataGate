package com.datagate.openapi.api;

import com.datagate.common.error.ErrorResponse;
import com.datagate.openapi.application.RateLimiter;
import com.datagate.openapi.domain.RateLimitDecision;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Open API 사용량 제한 필터 (FR-09). {@link ApiKeyAuthenticationFilter} 바로 다음에 있다 ({@link OpenApiSecurityConfig}).
 *
 * <ul>
 *   <li>인증되지 않은 요청은 세지 않고 넘긴다 → 뒤에서 401. 키를 모르면 누구의 한도인지 알 수 없다</li>
 *   <li>허용: X-RateLimit-Limit / Remaining / Reset 헤더를 붙이고 다음으로. 400·404로 끝나는 호출도 센다</li>
 *   <li>거부: 429 + 같은 헤더 + Retry-After, 컨트롤러까지 가지 않는다</li>
 *   <li>카운터 장애(fail-open): 헤더 없이 통과. 모르는 값을 헤더로 주지 않는다</li>
 * </ul>
 * <p>@Component로 등록하지 않는다 (서블릿 필터로 중복 등록됨).
 */
public class RateLimitFilter extends OncePerRequestFilter {

    public static final String LIMIT_HEADER = "X-RateLimit-Limit";
    public static final String REMAINING_HEADER = "X-RateLimit-Remaining";
    public static final String RESET_HEADER = "X-RateLimit-Reset";
    static final String EXCEEDED_CODE = "RATE_LIMIT_EXCEEDED";
    static final String EXCEEDED_MESSAGE = "일일 호출 한도를 초과했습니다.";

    private final RateLimiter rateLimiter;
    private final JsonMapper jsonMapper;

    public RateLimitFilter(RateLimiter rateLimiter, JsonMapper jsonMapper) {
        this.rateLimiter = rateLimiter;
        this.jsonMapper = jsonMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof ApiKeyAuthentication apiKey)) {
            chain.doFilter(request, response);
            return;
        }

        Optional<RateLimitDecision> checked = rateLimiter.check(apiKey.getPrincipal());
        if (checked.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }

        RateLimitDecision decision = checked.get();
        response.setHeader(LIMIT_HEADER, String.valueOf(decision.limit()));
        response.setHeader(REMAINING_HEADER, String.valueOf(decision.remaining()));
        response.setHeader(RESET_HEADER, String.valueOf(decision.resetEpochSeconds()));
        if (decision.allowed()) {
            chain.doFilter(request, response);
            return;
        }

        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(decision.retryAfterSeconds()));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(jsonMapper.writeValueAsString(new ErrorResponse(EXCEEDED_CODE, EXCEEDED_MESSAGE)));
    }
}
