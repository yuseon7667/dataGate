package com.datagate.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * {@code @Scheduled} 작업 실행을 켠다 (FR-07 API 키 만료 스케줄러). 메인 클래스가 아니라 별도 설정에 두는 이유는 JpaAuditingConfig와 같다.
 *
 * <p>개별 작업은 cron을 설정값으로 받고, 테스트 프로필에서는 {@code "-"}(Spring의 "실행 안 함")로 꺼서 테스트가 작업 메서드를 직접 부른다.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {
}
