package com.datagate.usage.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 어제 사용량을 주기적으로 집계한다 (FR-10). 주기는 {@code datagate.usage.aggregate-cron} (기본 매시 10분, 테스트는 "-"로 끔).
 *
 * <p>매시 10분은 KST·UTC 어느 시간대로 해석해도 같은 순간이라(시차가 정확히 몇 시간) cron에 zone을 주지 않는다.
 * "어제"는 서비스가 {@code datagate.rate-limit.zone}으로 계산한다.
 * 중복 실행 방지(ShedLock 등)는 없다: upsert라 서버가 여러 대여도 결과가 같다 (EC2 한 대).
 */
@Component
public class UsageAggregationScheduler {

    private static final Logger log = LoggerFactory.getLogger(UsageAggregationScheduler.class);

    private final UsageAggregationService aggregationService;

    public UsageAggregationScheduler(UsageAggregationService aggregationService) {
        this.aggregationService = aggregationService;
    }

    @Scheduled(cron = "${datagate.usage.aggregate-cron}")
    public void aggregateYesterday() {
        UsageAggregationResult result = aggregationService.aggregateYesterday();
        if (result.saved() > 0) {
            log.info("사용량 집계: {} 키 {}개 저장 (건너뜀 {})", result.date(), result.saved(), result.skipped());
        }
    }
}
