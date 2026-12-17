package com.datagate.common.tenant;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.transaction.autoconfigure.TransactionManagerCustomizers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Boot 기본 JpaTransactionManager를 {@link TenantFilterJpaTransactionManager}로 바꾼다.
 *
 * <p>Boot 4.2 JPA 자동 설정(JpaBaseConfiguration.transactionManager)은 @ConditionalOnMissingBean(TransactionManager.class)라
 * 여기서 빈을 만들면 자동 설정 빈은 생기지 않는다. 자동 설정과 같게 TransactionManagerCustomizers(spring.transaction.* 속성)를 적용한다.
 * EntityManagerFactory는 JpaTransactionManager가 BeanFactory에서 기본 빈을 찾는다 (자동 설정도 같은 방식).
 */
@Configuration(proxyBeanMethods = false)
public class TenantFilterConfig {

    @Bean
    PlatformTransactionManager transactionManager(ObjectProvider<TransactionManagerCustomizers> customizers) {
        TenantFilterJpaTransactionManager transactionManager = new TenantFilterJpaTransactionManager();
        customizers.ifAvailable(c -> c.customize(transactionManager));
        return transactionManager;
    }
}
