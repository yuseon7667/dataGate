package com.datagate.apikey.application;

import com.datagate.apikey.domain.ApiKey;
import com.datagate.apikey.domain.ApiKeyGenerator;
import com.datagate.apikey.domain.ApiKeyGenerator.GeneratedApiKey;
import com.datagate.apikey.infra.ApiKeyRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * API 키 발급 (FR-07). 누가 발급받을 수 있는지(신청자 본인, 승인된 신청)는 호출하는 ApiApplicationService가 확인한다.
 */
@Service
public class ApiKeyService {

    private final ApiKeyRepository apiKeyRepository;
    private final ApiKeyGenerator generator;
    private final Clock clock;

    public ApiKeyService(ApiKeyRepository apiKeyRepository, Clock clock) {
        this.apiKeyRepository = apiKeyRepository;
        this.generator = new ApiKeyGenerator();
        this.clock = clock;
    }

    /**
     * 키를 만들어 해시와 prefix만 저장하고, 원문은 반환값으로만 돌려준다. 만료 = 발급 시각 + 30일.
     *
     * <p>saveAndFlush로 INSERT를 바로 보내 신청당 1개(application_id UNIQUE) 위반을 이 호출 안에서 드러낸다.
     * 동시 발급 요청은 사전 확인을 함께 통과해도 UNIQUE가 하나만 남긴다 (DataIntegrityViolationException → 409).
     */
    @Transactional
    public IssuedApiKey issue(Long applicationId, Long ownerTenantId, Long applicantTenantId) {
        GeneratedApiKey generated = generator.generate();
        LocalDateTime now = LocalDateTime.now(clock);
        ApiKey saved = apiKeyRepository.saveAndFlush(
                new ApiKey(applicationId, ownerTenantId, applicantTenantId, generated.hash(), generated.prefix(), now));
        return new IssuedApiKey(saved.getId(), applicationId, generated.raw(), saved.getPrefix(), saved.getExpiresAt());
    }
}
