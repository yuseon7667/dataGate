package com.datagate.openapi.application;

import com.datagate.apikey.domain.ApiKeyGenerator;
import com.datagate.openapi.domain.OpenApiPrincipal;
import com.datagate.openapi.infra.OpenApiKeyLookup;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * 요청의 API 키 원문을 확인한다 (FR-08). 원문을 SHA-256으로 해시해 {@code key_hash}로 찾고,
 * {@code ApiKey.isUsable(now)}로 판정한다. 만료는 상태가 아니라 시각 기준이라 만료 스케줄러가 돌기 전이어도 정확하다.
 *
 * <p>실패 이유(없음·만료·폐기)를 구분해 돌려주지 않는다. 호출자가 응답으로 키 상태를 알아내지 못하게 모두 같은 401이다.
 * 원문은 로그·예외에 남기지 않는다.
 */
@Service
public class ApiKeyAuthenticator {

    private final OpenApiKeyLookup keyLookup;
    private final Clock clock;

    public ApiKeyAuthenticator(OpenApiKeyLookup keyLookup, Clock clock) {
        this.keyLookup = keyLookup;
        this.clock = clock;
    }

    /** @return 쓸 수 있는 키면 호출자, 아니면(없음·빈 값·만료·폐기) 비어 있음 */
    public Optional<OpenApiPrincipal> authenticate(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            return Optional.empty();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        return keyLookup.findByHash(ApiKeyGenerator.hash(rawKey))
                .filter(match -> match.apiKey().isUsable(now))
                .map(match -> new OpenApiPrincipal(match.apiKey().getId(), match.datasetId(), match.plan()));
    }
}
