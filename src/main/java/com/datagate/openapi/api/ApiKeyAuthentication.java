package com.datagate.openapi.api;

import com.datagate.openapi.domain.OpenApiPrincipal;
import org.springframework.security.authentication.AbstractAuthenticationToken;

import java.util.List;

/**
 * API 키 인증이 끝난 요청의 Authentication. 컨트롤러는 {@code @AuthenticationPrincipal OpenApiPrincipal}로 꺼낸다.
 * 키 원문은 담지 않는다 (credentials 없음).
 */
public class ApiKeyAuthentication extends AbstractAuthenticationToken {

    private final OpenApiPrincipal principal;

    public ApiKeyAuthentication(OpenApiPrincipal principal) {
        super(List.of()); // 역할 구분이 없다. 키가 가리키는 데이터셋으로만 범위를 정한다
        this.principal = principal;
        setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    @Override
    public OpenApiPrincipal getPrincipal() {
        return principal;
    }
}
