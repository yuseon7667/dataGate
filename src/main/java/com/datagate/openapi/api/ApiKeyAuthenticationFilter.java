package com.datagate.openapi.api;

import com.datagate.openapi.application.ApiKeyAuthenticator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * {@code X-API-Key} 헤더의 키로 인증한다 (FR-08, 결정 1). {@code /open-api/**} 체인에만 있다 ({@link OpenApiSecurityConfig}).
 *
 * <p>키가 맞으면 SecurityContext에 {@link ApiKeyAuthentication}을 넣고, 아니면 아무것도 하지 않고 넘긴다.
 * 그러면 인가 단계({@code authenticated()})에서 막혀 체인의 AuthenticationEntryPoint가 401을 돌려준다.
 * 헤더 없음·틀린 키·만료·폐기가 모두 같은 응답이 되도록 401은 한 곳에서만 만든다.
 *
 * <p>TenantContext를 채우지 않는다 (결정 2). 범위는 키가 가리키는 데이터셋이다.
 * <p>@Component로 등록하지 않는다. 그러면 Boot가 서블릿 필터로도 등록해 모든 경로에서 한 번 더 실행된다.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-API-Key";

    private final ApiKeyAuthenticator authenticator;

    public ApiKeyAuthenticationFilter(ApiKeyAuthenticator authenticator) {
        this.authenticator = authenticator;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        authenticator.authenticate(request.getHeader(HEADER)).ifPresent(principal -> {
            SecurityContext context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(new ApiKeyAuthentication(principal));
            SecurityContextHolder.setContext(context);
        });
        chain.doFilter(request, response);
    }
}
