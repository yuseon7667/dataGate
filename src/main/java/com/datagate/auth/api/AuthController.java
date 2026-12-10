package com.datagate.auth.api;

import com.datagate.auth.api.dto.LoginRequest;
import com.datagate.auth.api.dto.MeResponse;
import com.datagate.auth.api.dto.SignupRequest;
import com.datagate.auth.api.dto.SignupResponse;
import com.datagate.auth.api.dto.TokenResponse;
import com.datagate.auth.application.AuthService;
import com.datagate.auth.application.JwtTokenProvider;
import com.datagate.common.config.JwtConfig;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public SignupResponse signup(@Valid @RequestBody SignupRequest request) {
        return authService.signup(request);
    }

    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        JwtTokenProvider.IssuedToken token = authService.login(request.tenantCode(), request.email(), request.password());
        return TokenResponse.bearer(token.value(), token.expiresInSeconds());
    }

    /** 토큰 검증 확인용. 토큰이 없거나 만료·위조됐으면 Spring Security가 401로 막는다. */
    @GetMapping("/me")
    public MeResponse me(@AuthenticationPrincipal Jwt jwt) {
        Number tenantId = jwt.getClaim(JwtConfig.TENANT_ID_CLAIM);
        return new MeResponse(
                Long.valueOf(jwt.getSubject()),
                tenantId == null ? null : tenantId.longValue(),
                jwt.getClaimAsString(JwtConfig.ROLE_CLAIM));
    }
}
