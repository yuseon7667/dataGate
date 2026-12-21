package com.datagate.openapi.api;

import com.datagate.common.error.ErrorResponse;
import com.datagate.openapi.application.ApiKeyAuthenticator;
import com.datagate.openapi.application.RateLimiter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;

/**
 * {@code /open-api/**} 전용 보안 체인 (FR-08). API 키({@code X-API-Key})로만 인증하고 JWT는 받지 않는다.
 *
 * <p>왜 체인을 따로 두나: 내부 API(/api/**)는 JWT + TenantContext, Open API는 API 키 + 데이터셋 범위로 인증 방식과 범위가 다르다.
 * 한 체인에 두 인증을 섞으면 "JWT로 Open API 호출", "API 키로 내부 API 호출" 같은 조합을 막는 조건이 흩어진다.
 * {@code securityMatcher}로 경로를 나누면 각 체인은 자기 인증 하나만 안다.
 *
 * <p>{@code @Order(1)}: 경로 조건이 있는 체인이 모든 요청을 받는 기본 체인(SecurityConfig)보다 먼저 검사돼야 한다.
 */
@Configuration
public class OpenApiSecurityConfig {

    static final String UNAUTHORIZED_MESSAGE = "API 키가 없거나 올바르지 않습니다.";

    @Bean
    @Order(1)
    SecurityFilterChain openApiSecurityFilterChain(HttpSecurity http, ApiKeyAuthenticator authenticator, RateLimiter rateLimiter,
                                                   JsonMapper jsonMapper) throws Exception {
        http
                .securityMatcher("/open-api/**")
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .exceptionHandling(ex -> ex.authenticationEntryPoint(unauthorized(jsonMapper)))
                .addFilterBefore(new ApiKeyAuthenticationFilter(authenticator), AnonymousAuthenticationFilter.class)
                // FR-09: 인증 바로 다음에 사용량 제한. 인증된 키만 센다
                .addFilterAfter(new RateLimitFilter(rateLimiter, jsonMapper), ApiKeyAuthenticationFilter.class);
        return http.build();
    }

    /** 헤더 없음·틀린 키·만료·폐기 모두 같은 본문의 401. */
    private static AuthenticationEntryPoint unauthorized(JsonMapper jsonMapper) {
        return (request, response, exception) -> {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write(jsonMapper.writeValueAsString(
                    new ErrorResponse("AUTHENTICATION_FAILED", UNAUTHORIZED_MESSAGE)));
        };
    }
}
