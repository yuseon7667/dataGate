package com.datagate.common.config;

import com.datagate.common.tenant.TenantContextFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.json.JsonMapper;

/**
 * 보안 설정. health·Swagger·회원가입·로그인만 열고, 나머지는 JWT(Bearer 토큰)가 있어야 한다.
 * 토큰이 없거나 만료·위조됐으면 resource server가 401을 돌려준다.
 * {@code /open-api/**}는 이 체인이 아니라 API 키 전용 체인(openapi.api.OpenApiSecurityConfig, @Order(1))이 먼저 받는다 (FR-08).
 * Bearer 인증 바로 뒤에서 토큰의 tenantId로 TenantContext를 채운다 (FR-03).
 */
@Configuration
@EnableMethodSecurity // 컨트롤러 메서드의 @PreAuthorize("hasRole('OWNER')") 등을 켠다 (FR-02)
public class SecurityConfig {

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthenticationConverter jwtAuthenticationConverter,
                                           JsonMapper jsonMapper) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/signup", "/api/auth/login").permitAll()
                        // 에러 응답(400·401·409 등)을 그대로 돌려주려면 /error도 열어 둬야 한다
                        .requestMatchers("/error").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)))
                .addFilterAfter(new TenantContextFilter(jsonMapper), BearerTokenAuthenticationFilter.class);
        return http.build();
    }
}
