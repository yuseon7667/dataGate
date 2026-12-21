package com.datagate.apikey.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 만료된 ACTIVE 키를 주기적으로 EXPIRED로 바꾼다 (FR-07). 주기는 {@code datagate.api-key.expire-cron} (기본 1시간, 테스트는 "-"로 끔).
 *
 * <p>키를 쓸 수 있는지는 상태가 아니라 expires_at으로 판단하므로({@code ApiKey.isUsable}), 이 작업이 늦어도 만료 키가 쓰이지 않는다.
 * 목록 화면의 상태값을 실제와 맞추는 용도다. 같은 UPDATE를 여러 번 해도 결과가 같아 서버가 여러 대여도 중복 실행 방지가 필요 없다.
 */
@Component
public class ApiKeyExpiryScheduler {

    private static final Logger log = LoggerFactory.getLogger(ApiKeyExpiryScheduler.class);

    private final ApiKeyService apiKeyService;

    public ApiKeyExpiryScheduler(ApiKeyService apiKeyService) {
        this.apiKeyService = apiKeyService;
    }

    @Scheduled(cron = "${datagate.api-key.expire-cron}")
    public void expireOverdueKeys() {
        int expired = apiKeyService.expireOverdue();
        if (expired > 0) {
            log.info("만료된 API 키 {}건을 EXPIRED로 바꿨습니다.", expired);
        }
    }
}
