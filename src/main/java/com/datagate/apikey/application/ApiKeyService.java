package com.datagate.apikey.application;

import com.datagate.apikey.domain.ApiKey;
import com.datagate.apikey.domain.ApiKeyGenerator;
import com.datagate.apikey.domain.ApiKeyGenerator.GeneratedApiKey;
import com.datagate.apikey.infra.ApiKeyRepository;
import com.datagate.common.error.BusinessException;
import com.datagate.common.tenant.TenantContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * API 키 발급·폐기·만료 처리 (FR-07). 누가 발급·폐기할 수 있는지(신청자 본인, 소유 테넌트)는 호출하는 ApiApplicationService가 확인한다.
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

    /**
     * 신청의 키를 폐기한다 (ACTIVE → REVOKED). 호출하는 쪽 트랜잭션 안에서 부른다.
     *
     * @throws BusinessException 404 키가 아직 발급되지 않음
     * @throws com.datagate.common.error.InvalidStateException 409 이미 REVOKED·EXPIRED
     */
    @Transactional
    public ApiKey revoke(Long applicationId) {
        ApiKey key = apiKeyRepository.findByApplicationId(applicationId)
                .orElseThrow(() -> new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "발급된 API 키가 없습니다."));
        key.revoke(LocalDateTime.now(clock));
        return key;
    }

    /** 지금 시각 기준으로 만료된 ACTIVE 키를 EXPIRED로 바꾼다 (스케줄러용). */
    @Transactional
    public int expireOverdue() {
        return expireOverdue(LocalDateTime.now(clock));
    }

    /**
     * {@code now} 기준으로 만료된(expires_at ≤ now) ACTIVE 키를 EXPIRED로 바꾼다. 모든 테넌트의 키가 대상이다.
     *
     * <p>TenantContext가 있으면 테넌트 필터가 켜져 한 테넌트의 키만 처리될 수 있으므로 거부한다.
     * 스케줄러는 요청 스레드가 아니라 TenantContext가 비어 있다.
     *
     * @throws IllegalStateException TenantContext가 채워져 있음
     */
    @Transactional
    public int expireOverdue(LocalDateTime now) {
        if (TenantContext.current().isPresent()) {
            throw new IllegalStateException("만료 처리는 모든 테넌트 대상이라 TenantContext 없이 실행해야 합니다.");
        }
        return apiKeyRepository.expireOverdue(now);
    }
}
