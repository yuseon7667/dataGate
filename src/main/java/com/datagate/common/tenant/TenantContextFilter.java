package com.datagate.common.tenant;

import com.datagate.common.config.JwtConfig;
import com.datagate.common.error.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * JWT의 tenantId 클레임으로 {@link TenantContext}를 채우고, 요청이 끝나면 비운다.
 *
 * <p>Security 체인에서 Bearer 토큰 인증 바로 뒤에 둔다 (SecurityConfig). 컨트롤러 밖에서 예외가 나도 finally에서 비운다.
 * 인증되지 않은 요청(가입·로그인 등 열린 경로)은 TenantContext가 빈 채로 지나간다.
 * 인증됐는데 tenantId 클레임이 없으면 401. 테넌트 없이 진행하면 필터가 꺼진 상태가 되기 때문이다.
 *
 * <p>@Component로 등록하지 않는다. 그러면 Boot가 서블릿 필터로도 등록해 Security 체인 밖에서 한 번 더 실행된다.
 */
public class TenantContextFilter extends OncePerRequestFilter {

    static final String MISSING_TENANT_MESSAGE = "토큰에 테넌트 정보가 없습니다.";

    private final JsonMapper jsonMapper;

    public TenantContextFilter(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication instanceof JwtAuthenticationToken jwtAuthentication) {
            Object claim = jwtAuthentication.getToken().getClaim(JwtConfig.TENANT_ID_CLAIM);
            if (!(claim instanceof Number tenantId)) {
                writeUnauthorized(response);
                return;
            }
            TenantContext.set(tenantId.longValue());
        }
        try {
            chain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }

    private void writeUnauthorized(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(jsonMapper.writeValueAsString(new ErrorResponse("AUTHENTICATION_FAILED", MISSING_TENANT_MESSAGE)));
    }
}
